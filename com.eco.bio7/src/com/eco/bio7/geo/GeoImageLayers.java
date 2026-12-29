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

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.ImageRoi;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;

/**
 * Image layers of a georeferenced image: another raster (a file or an open
 * image) warped with GDAL onto the grid of the image and drawn over it as an
 * image of the overlay, for maps (a hillshade, a background or historic map,
 * a classification). Display layers: their colors are drawn, the values stay
 * those of the image. Blend modes: normal (with an opacity) and multiply (the
 * relief of a hillshade through the colors below, computed for the display of
 * the image and updated when it changes).
 */
final class GeoImageLayers {

	/** The name of an image layer (property of its ImageRoi). */
	static final String LAYER = "geo_image_layer";
	/** The blend mode ("multiply", else normal), the opacity (0-1) and hidden ("true"). */
	static final String BLEND = "geo_blend", OPACITY = "geo_opacity", HIDDEN = "geo_hidden";

	private static final String TITLE = "Add Image Layer";
	static final String[] COLORS = { "Auto (RGB, palette or gray)", "Gray", "Terrain", "Viridis", "Hillshade (of an elevation model)" };
	private static final String[] RESAMPLING = { "Auto", "Nearest (classes)", "Bilinear", "Cubic" };
	static final String[] BLENDS = { "Normal", "Multiply" };
	private static final String[] AS = { "Image layer (colors, for maps)", "Aligned image (values, for analysis)" };

	/* The colors of the layers (ARGB, the size of the image): for multiply the composite is computed again */
	private static final Map<ImageRoi, int[]> SOURCES = new WeakHashMap<>();
	/* The display of the image and the layers of the last composite (by image) */
	private static final Map<ImagePlus, String> COMPOSED = new WeakHashMap<>();
	/* The layers whose image is a multiply composite (not their own colors) */
	private static final Map<ImageRoi, Boolean> COMPOSITES = new WeakHashMap<>();

	private GeoImageLayers() {
	}

	/* ------------------------------------------------------------- the model */

	/** The image layers of the image (bottom first, in the order of the overlay). */
	static List<ImageRoi> layers(ImagePlus imp) {
		List<ImageRoi> out = new ArrayList<>();
		Overlay ov = imp == null ? null : imp.getOverlay();
		if (ov != null) {
			for (Roi r : ov.toArray()) {
				if (r instanceof ImageRoi ir && ir.getProperty(LAYER) != null) {
					out.add(ir);
				}
			}
		}
		return out;
	}

	static boolean isLayer(Roi r) {
		return r instanceof ImageRoi && r.getProperty(LAYER) != null;
	}

	static ImageRoi find(ImagePlus imp, String name) {
		for (ImageRoi r : layers(imp)) {
			if (name.equals(r.getProperty(LAYER))) {
				return r;
			}
		}
		return null;
	}

	static boolean hidden(Roi r) {
		return "true".equals(r.getProperty(HIDDEN));
	}

	static boolean multiply(Roi r) {
		return "multiply".equals(r.getProperty(BLEND));
	}

	static double opacity(Roi r) {
		try {
			return Math.max(0, Math.min(1, Double.parseDouble(r.getProperty(OPACITY))));
		} catch (RuntimeException e) {
			return 1;
		}
	}

	/** A short description for the Layers view (e.g. "image, multiply 80%"). */
	static String describe(Roi r) {
		return "image, " + (multiply(r) ? "multiply " : "") + Math.round(opacity(r) * 100) + "%";
	}

	/** The state of the layers (to see changes). */
	static String signature(ImagePlus imp) {
		StringBuilder sb = new StringBuilder();
		for (ImageRoi r : layers(imp)) {
			sb.append(r.getProperty(LAYER)).append('/').append(r.getProperty(BLEND)).append('/').append(r.getProperty(OPACITY)).append('/').append(r.getProperty(HIDDEN))
					.append(';');
		}
		return sb.toString();
	}

	static void setHidden(ImagePlus imp, String name, boolean hide) {
		ImageRoi r = find(imp, name);
		if (r != null) {
			r.setProperty(HIDDEN, hide ? "true" : null);
			update(imp);
		}
	}

	static void setOpacity(ImagePlus imp, String name, double opacity) {
		ImageRoi r = find(imp, name);
		if (r != null) {
			r.setProperty(OPACITY, String.valueOf(Math.max(0, Math.min(1, opacity))));
			update(imp);
		}
	}

	static void setBlend(ImagePlus imp, String name, boolean multiply) {
		ImageRoi r = find(imp, name);
		if (r != null) {
			r.setProperty(BLEND, multiply ? "multiply" : null);
			update(imp);
		}
	}

	static boolean rename(ImagePlus imp, String name, String to) {
		if (to == null || to.isBlank() || find(imp, to) != null) {
			return false;
		}
		ImageRoi r = find(imp, name);
		if (r == null) {
			return false;
		}
		r.setProperty(LAYER, to);
		r.setName("Image layer: " + to);
		return true;
	}

	static void remove(ImagePlus imp, String name) {
		ImageRoi r = find(imp, name);
		if (r != null) {
			imp.getOverlay().remove(r);
			SOURCES.remove(r);
			update(imp);
		}
	}

	/** Moves an image layer up (dir -1: drawn later) or down (1) among the image layers. */
	static void move(ImagePlus imp, String name, int dir) {
		List<ImageRoi> list = layers(imp);
		ImageRoi r = find(imp, name);
		int i = list.indexOf(r);
		/* The list is bottom first: up in the view is later in the overlay */
		int j = i - dir;
		if (r == null || j < 0 || j >= list.size()) {
			return;
		}
		ImageRoi other = list.get(j);
		Overlay ov = imp.getOverlay();
		Roi[] all = ov.toArray();
		int a = indexOf(all, r), b = indexOf(all, other);
		all[a] = other;
		all[b] = r;
		ov.clear();
		for (Roi x : all) {
			ov.add(x);
		}
		update(imp);
	}

	private static int indexOf(Roi[] all, Roi r) {
		for (int i = 0; i < all.length; i++) {
			if (all[i] == r) {
				return i;
			}
		}
		return -1;
	}

	/* ------------------------------------------------------- the composite */

	/** Computes the layers again if the display of the image or the layers changed (multiply). */
	static void sync(ImagePlus imp) {
		if (imp == null || layers(imp).isEmpty()) {
			return;
		}
		if (!displayKey(imp).equals(COMPOSED.get(imp))) {
			update(imp);
		}
	}

	/* The display of the image and the state of the layers */
	private static String displayKey(ImagePlus imp) {
		ImageProcessor ip = imp.getProcessor();
		int lut = ip instanceof ColorProcessor ? 0 : Arrays.hashCode(ip.getLut().getBytes());
		return imp.getID() + "/" + imp.getCurrentSlice() + "/" + ip.getMin() + "/" + ip.getMax() + "/" + lut + "/" + imp.getWidth() + "x" + imp.getHeight() + "/"
				+ (ip instanceof ColorProcessor ? Arrays.hashCode((int[]) ip.getPixels()) : 0) + "/" + signature(imp);
	}

	/**
	 * Applies the opacity, the blend mode and the visibility of the layers: a
	 * normal layer draws its colors with its opacity, a multiply layer the
	 * product of the colors below (the image and the layers below) and its colors.
	 */
	static void update(ImagePlus imp) {
		List<ImageRoi> list = layers(imp);
		if (list.isEmpty()) {
			COMPOSED.remove(imp);
			imp.updateAndDraw();
			return;
		}
		int w = imp.getWidth(), h = imp.getHeight();
		int[] below = null;
		Overlay ov = imp.getOverlay();
		for (ImageRoi layer : list) {
			ImageRoi r = layer;
			int[] src = SOURCES.get(r);
			double op = opacity(r);
			if (hidden(r)) {
				r.setOpacity(0);
				continue;
			}
			if (!multiply(r) || src == null || src.length != w * h) {
				if (src != null && src.length == w * h && COMPOSITES.containsKey(r)) {
					/* Normal again: its own colors */
					ImageRoi own = image(src, w, h);
					copyProperties(r, own);
					ov.set(own, indexOf(ov.toArray(), r));
					SOURCES.put(own, src);
					SOURCES.remove(r);
					COMPOSITES.remove(r);
					r = own;
				}
				r.setOpacity(op);
				if (src != null && src.length == w * h) {
					if (below == null) {
						below = display(imp);
					}
					over(below, src, op);
				}
				if (multiply(r) && src == null) {
					/* A saved multiply layer (without its colors): drawn as it was composed */
					r.setOpacity(1);
				}
				continue;
			}
			if (below == null) {
				below = display(imp);
			}
			int[] out = new int[w * h];
			for (int i = 0; i < out.length; i++) {
				int s = src[i], b = below[i];
				double a = (s >>> 24) / 255.0 * op;
				if (a <= 0) {
					out[i] = 0;
					continue;
				}
				int rr = mix((b >> 16) & 255, ((b >> 16) & 255) * ((s >> 16) & 255) / 255, a);
				int gg = mix((b >> 8) & 255, ((b >> 8) & 255) * ((s >> 8) & 255) / 255, a);
				int bb = mix(b & 255, (b & 255) * (s & 255) / 255, a);
				out[i] = 0xff000000 | rr << 16 | gg << 8 | bb;
				below[i] = out[i];
			}
			ImageRoi composed = image(out, w, h);
			copyProperties(r, composed);
			composed.setOpacity(1);
			int index = indexOf(ov.toArray(), r);
			ov.set(composed, index);
			SOURCES.put(composed, src);
			SOURCES.remove(r);
			COMPOSITES.remove(r);
			COMPOSITES.put(composed, Boolean.TRUE);
		}
		COMPOSED.put(imp, displayKey(imp));
		imp.updateAndDraw();
	}

	private static int mix(int a, int b, double t) {
		return (int) Math.round(a + (b - a) * t);
	}

	/* The colors of the layer over the colors below (normal blend) */
	private static void over(int[] below, int[] src, double op) {
		for (int i = 0; i < below.length; i++) {
			int s = src[i], b = below[i];
			double a = (s >>> 24) / 255.0 * op;
			if (a > 0) {
				below[i] = 0xff000000 | mix((b >> 16) & 255, (s >> 16) & 255, a) << 16 | mix((b >> 8) & 255, (s >> 8) & 255, a) << 8 | mix(b & 255, s & 255, a);
			}
		}
	}

	/* The image as it is displayed (RGB of the LUT and the display range of the current slice) */
	private static int[] display(ImagePlus imp) {
		ColorProcessor cp;
		if (imp.isComposite()) {
			boolean hide = imp.getHideOverlay();
			imp.setHideOverlay(true);
			try {
				cp = (ColorProcessor) imp.flatten().getProcessor();
			} finally {
				imp.setHideOverlay(hide);
			}
		} else {
			ImageProcessor ip = imp.getProcessor();
			cp = ip instanceof ColorProcessor c ? c : ip.convertToColorProcessor();
		}
		return ((int[]) cp.getPixels()).clone();
	}

	private static ImageRoi image(int[] argb, int w, int h) {
		BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		bi.setRGB(0, 0, w, h, argb, 0, w);
		return new ImageRoi(0, 0, bi);
	}

	private static void copyProperties(Roi from, Roi to) {
		to.setName(from.getName());
		for (String k : new String[] { LAYER, BLEND, OPACITY, HIDDEN, "geo_image_source" }) {
			if (from.getProperty(k) != null) {
				to.setProperty(k, from.getProperty(k));
			}
		}
	}

	/** The colors of the layer (ARGB of the image size; for Map Layout and the export), null if unknown. */
	static int[] colors(ImageRoi r) {
		return SOURCES.get(r);
	}

	/* ------------------------------------------------------------- adding */

	/** The dialog: a file or an open image as image layer (or aligned image) of the current image. */
	static void add(Shell shell, ImagePlus imp) {
		if (imp == null) {
			GeoAnalysis.info(shell, TITLE, "Open a georeferenced image first: the image layer is warped onto its grid.");
			return;
		}
		double[] gt = GdalExport.geoTransform(imp);
		String wkt = GdalExport.projection(imp);
		if (gt == null || wkt == null) {
			GeoAnalysis.info(shell, TITLE, "The image " + imp.getTitle() + " has no coordinate system: an image layer needs a georeferenced image (open the raster with GDAL).");
			return;
		}
		if (gt[2] != 0 || gt[4] != 0) {
			GeoAnalysis.info(shell, TITLE, "The image " + imp.getTitle() + " is rotated (a rotated geotransform): image layers need a north-up image.");
			return;
		}
		/* The open georeferenced images besides the current one */
		List<ImagePlus> open = new ArrayList<>();
		List<String> sources = new ArrayList<>(List.of("A file (below)"));
		int[] ids = WindowManager.getIDList();
		if (ids != null) {
			for (int id : ids) {
				ImagePlus o = WindowManager.getImage(id);
				if (o != null && o != imp && GdalExport.projection(o) != null && GdalExport.geoTransform(o) != null) {
					open.add(o);
					sources.add("Image: " + o.getTitle());
				}
			}
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"Another raster warped onto the grid of " + imp.getTitle() + " (coordinate system, extent, pixel size) and drawn over it: e.g. a hillshade, "
						+ "a background or historic map, a classification. An image layer shows colors (the values stay those of the image); "
						+ "an aligned image keeps the values for the analysis (a new image).",
				"Add");
		int source = d.choice("Source:", sources.toArray(String[]::new), 0, "A raster file (GeoTIFF, JPEG 2000, ...) or an open georeferenced image");
		int file = d.file("File:", "The raster file (any format of GDAL)");
		int colors = d.choice("Colors:", COLORS, 0,
				"Auto: the RGB bands, the palette of the file or gray; one band: gray, terrain or viridis (stretched); hillshade: the relief of an elevation model (best with Multiply)");
		int zFactor = d.text("Hillshade Z factor:", "1", "The vertical exaggeration of the hillshade (e.g. 3-10 for gentle terrain)");
		int resampling = d.choice("Resampling:", RESAMPLING, 0, "Auto: nearest for palettes (classes), else bilinear");
		int blend = d.choice("Blend:", BLENDS, 0, "Normal: the colors with the opacity; Multiply: the colors below darkened by the layer (a hillshade through a land cover)");
		int opacity = d.text("Opacity %:", "70", "The opacity of the layer (0-100)");
		int as = d.choice("Add as:", AS, 0, "An image layer for maps (colors), or an aligned image with the values (a new image on the grid of " + imp.getTitle() + ")");
		d.onChange(x -> {
			x.enable(file, sources.get(0).equals(x.live(source)));
			boolean layer = AS[0].equals(x.live(as));
			x.enable(colors, layer);
			x.enable(zFactor, layer && COLORS[4].equals(x.live(colors)));
			x.enable(blend, layer);
			x.enable(opacity, layer);
			/* A hillshade is meant to be multiplied */
			if (COLORS[4].equals(x.live(colors)) && !"hillshade".equals(x.getShell().getData("lastColors"))) {
				x.set(blend, BLENDS[1]);
			}
			x.getShell().setData("lastColors", COLORS[4].equals(x.live(colors)) ? "hillshade" : "");
		});
		if (d.open() != org.eclipse.jface.window.Window.OK) {
			return;
		}
		int si = d.index(source);
		Path chosen = si == 0 && !d.get(file).isEmpty() ? Paths.get(d.get(file)) : null;
		ImagePlus other = si > 0 ? open.get(si - 1) : null;
		if (chosen == null && other == null) {
			GeoAnalysis.info(shell, TITLE, "Choose a raster file or an open image.");
			return;
		}
		int colorMode = d.index(colors), method = d.index(resampling);
		boolean multiply = d.index(blend) == 1, aligned = d.index(as) == 1;
		double op = Math.max(0, Math.min(100, d.number(opacity, 70))) / 100;
		double z = d.number(zFactor, 1) > 0 ? d.number(zFactor, 1) : 1;
		String name = chosen != null ? chosen.getFileName().toString().replaceFirst("\\.[^.]+$", "") : other.getTitle().replaceFirst("\\.[^.]+$", "");
		GdalHandler.run(TITLE + ": " + name, shell, () -> {
			Path dir = Files.createTempDirectory("geoimagelayer");
			try {
				Path src = chosen;
				if (other != null) {
					src = dir.resolve("source.tif");
					GdalImageJ.exportGeoTiff(other, src);
				}
				if (!Files.isRegularFile(src)) {
					throw new GdalException("The file was not found: " + src);
				}
				if (!aligned && colorMode == 4) {
					src = hillshade(src, dir, z);
				}
				Path out = dir.resolve("aligned.tif");
				warp(src, out, imp, gt, wkt, method, !aligned);
				if (aligned) {
					ImagePlus a = GdalImageJ.open(out);
					a.setTitle(name + " (aligned to " + imp.getTitle().replaceFirst("\\.[^.]+$", "") + ").tif");
					a.setProperty(GdalImageJ.SOURCE, null);
					GeoAnalysis.show(a);
					return;
				}
				int[] argb = colors(out, imp.getWidth(), imp.getHeight(), colorMode, gt[5] > 0);
				String origin = chosen != null ? chosen.toString() : other.getTitle();
				Display.getDefault().syncExec(() -> addLayer(imp, name, argb, op, multiply, origin));
			} finally {
				GeoAnalysis.delete(dir);
			}
		});
	}

	/* Adds the layer above the other image layers (below the other overlay elements, e.g. texts) */
	static void addLayer(ImagePlus imp, String name, int[] argb, double opacity, boolean multiply, String source) {
		String unique = name;
		for (int n = 2; find(imp, unique) != null; n++) {
			unique = name + " " + n;
		}
		ImageRoi r = image(argb, imp.getWidth(), imp.getHeight());
		r.setName("Image layer: " + unique);
		r.setProperty(LAYER, unique);
		r.setProperty(OPACITY, String.valueOf(opacity));
		r.setProperty(BLEND, multiply ? "multiply" : null);
		r.setProperty("geo_image_source", source);
		SOURCES.put(r, argb);
		Overlay ov = imp.getOverlay();
		if (ov == null) {
			ov = new Overlay();
			imp.setOverlay(ov);
		}
		Roi[] all = ov.toArray();
		int at = 0;
		for (int i = 0; i < all.length; i++) {
			if (isLayer(all[i])) {
				at = i + 1;
			}
		}
		ov.clear();
		for (int i = 0; i <= all.length; i++) {
			if (i == at) {
				ov.add(r);
			}
			if (i < all.length) {
				ov.add(all[i]);
			}
		}
		imp.setHideOverlay(false);
		update(imp);
		System.out.println("GDAL: image layer " + unique + " on " + imp.getTitle() + (multiply ? " (multiply)" : ""));
	}

	/* The hillshade of an elevation model (gdaldem; degrees: the scale of meters per degree) */
	private static Path hillshade(Path dem, Path dir, double z) {
		Path out = dir.resolve("hillshade.tif");
		List<String> o = new ArrayList<>(List.of("-compute_edges", "-z", Double.toString(z)));
		try (GdalDataset ds = Gdal.open(dem.toString())) {
			String w = ds.projection();
			if (w != null && !w.isBlank()) {
				try (SpatialReference s = SpatialReference.fromWkt(w)) {
					if (s.isGeographic()) {
						o.addAll(List.of("-s", "111120"));
					}
				}
			}
		}
		Gdal.dem(dem.toString(), out.toString(), "hillshade", o.toArray(String[]::new));
		return out;
	}

	/* The raster warped onto the grid of the image (with an alpha band for a layer, else with the no data of the source) */
	private static void warp(Path src, Path out, ImagePlus imp, double[] gt, String wkt, int method, boolean alpha) {
		int w = imp.getWidth(), h = imp.getHeight();
		double x0 = gt[0], x1 = gt[0] + w * gt[1], y0 = gt[3], y1 = gt[3] + h * gt[5];
		String r = switch (method) {
		case 1 -> "near";
		case 2 -> "bilinear";
		case 3 -> "cubic";
		default -> {
			try (GdalDataset ds = Gdal.open(src.toString())) {
				yield ds.bandCount() == 1 && ds.band(1).colorTable() != null ? "near" : "bilinear";
			}
		}
		};
		List<String> o = new ArrayList<>(List.of("-overwrite", "-t_srs", wkt, "-te", Double.toString(Math.min(x0, x1)), Double.toString(Math.min(y0, y1)),
				Double.toString(Math.max(x0, x1)), Double.toString(Math.max(y0, y1)), "-ts", Integer.toString(w), Integer.toString(h), "-r", r));
		if (alpha) {
			o.add("-dstalpha");
		}
		Gdal.warp(src.toString(), out.toString(), o.toArray(String[]::new));
	}

	/* The colors of the warped raster (its last band: alpha) */
	static int[] colors(Path file, int w, int h, int mode, boolean flip) {
		try (GdalDataset ds = Gdal.open(file.toString())) {
			int n = ds.bandCount();
			if (ds.width() != w || ds.height() != h) {
				throw new GdalException("The warped raster has another size: " + ds.width() + " x " + ds.height());
			}
			boolean hasAlpha = n > 1 && "Alpha".equalsIgnoreCase(ds.band(n).colorInterpretation());
			int data = hasAlpha ? n - 1 : n;
			byte[] alpha = hasAlpha ? ds.band(n).readBytes() : null;
			int[] out = new int[w * h];
			GdalBand first = ds.band(1);
			int[] table = first.colorTable();
			if (mode == 0 && data >= 3 && table == null) {
				/* RGB (the first three bands; stretched if not bytes) */
				int[][] c = new int[3][];
				for (int b = 0; b < 3; b++) {
					c[b] = stretch(ds.band(b + 1).readFloats(), alpha, ds.band(b + 1).noData(), false);
				}
				for (int i = 0; i < out.length; i++) {
					out[i] = c[0][i] << 16 | c[1][i] << 8 | c[2][i];
				}
			} else if (mode == 0 && table != null) {
				/* The palette of the file */
				float[] v = first.readFloats();
				for (int i = 0; i < out.length; i++) {
					int k = Float.isNaN(v[i]) ? -1 : (int) v[i];
					out[i] = k >= 0 && k < table.length ? table[k] & 0xffffff : 0;
				}
			} else {
				/* One band with a color ramp (the hillshade: its values 0-255) */
				int[] g = stretch(first.readFloats(), alpha, first.noData(), mode == 4);
				int[][] ramp = mode == 2 ? TERRAIN : mode == 3 ? VIRIDIS : null;
				for (int i = 0; i < out.length; i++) {
					out[i] = ramp == null ? g[i] << 16 | g[i] << 8 | g[i] : ramp(ramp, g[i] / 255.0);
				}
			}
			/* The transparency: outside of the raster (alpha) and no data */
			Double nd = first.noData();
			for (int i = 0; i < out.length; i++) {
				int a = alpha == null ? 255 : alpha[i] & 255;
				out[i] = (out[i] & 0xffffff) | a << 24;
			}
			if (nd != null) {
				float[] v = first.readFloats();
				float f = nd.floatValue();
				for (int i = 0; i < out.length; i++) {
					if (v[i] == f || Float.isNaN(v[i])) {
						out[i] &= 0xffffff;
					}
				}
			}
			if (flip) {
				int[] row = new int[w];
				for (int y = 0; y < h / 2; y++) {
					System.arraycopy(out, y * w, row, 0, w);
					System.arraycopy(out, (h - 1 - y) * w, out, y * w, w);
					System.arraycopy(row, 0, out, (h - 1 - y) * w, w);
				}
			}
			return out;
		}
	}

	/* Values to 0-255: bytes as they are (fixed), else the 2 % to 98 % of the valid values */
	private static int[] stretch(float[] v, byte[] alpha, Double noData, boolean fixed) {
		float nd = noData == null ? Float.NaN : noData.floatValue();
		double lo = 0, hi = 255;
		if (!fixed) {
			float[] valid = new float[v.length];
			int n = 0;
			boolean bytes = true;
			for (int i = 0; i < v.length; i++) {
				if (!Float.isNaN(v[i]) && v[i] != nd && (alpha == null || alpha[i] != 0)) {
					valid[n++] = v[i];
					bytes &= v[i] >= 0 && v[i] <= 255 && v[i] == Math.rint(v[i]);
				}
			}
			if (n > 0 && !bytes) {
				float[] s = Arrays.copyOf(valid, n);
				Arrays.sort(s);
				lo = s[(int) (0.02 * (n - 1))];
				hi = s[(int) (0.98 * (n - 1))];
				if (hi <= lo) {
					lo = s[0];
					hi = s[n - 1] > lo ? s[n - 1] : lo + 1;
				}
			}
		}
		int[] out = new int[v.length];
		double k = 255 / (hi - lo);
		for (int i = 0; i < v.length; i++) {
			double g = Float.isNaN(v[i]) ? 0 : (v[i] - lo) * k;
			out[i] = (int) Math.max(0, Math.min(255, Math.round(g)));
		}
		return out;
	}

	private static final int[][] TERRAIN = { { 0, 0, 97, 71 }, { 38, 16, 122, 47 }, { 77, 232, 215, 125 }, { 128, 161, 67, 0 }, { 191, 130, 30, 30 },
			{ 230, 110, 110, 110 }, { 255, 255, 255, 255 } };
	private static final int[][] VIRIDIS = { { 0, 68, 1, 84 }, { 64, 59, 82, 139 }, { 128, 33, 145, 140 }, { 191, 94, 201, 98 }, { 255, 253, 231, 37 } };

	/* A color of a ramp (stops: position 0-255, r, g, b) */
	private static int ramp(int[][] stops, double t) {
		double p = t * 255;
		for (int i = 1; i < stops.length; i++) {
			if (p <= stops[i][0]) {
				int[] a = stops[i - 1], b = stops[i];
				double f = (p - a[0]) / Math.max(1, b[0] - a[0]);
				return mix(a[1], b[1], f) << 16 | mix(a[2], b[2], f) << 8 | mix(a[3], b[3], f);
			}
		}
		int[] l = stops[stops.length - 1];
		return l[1] << 16 | l[2] << 8 | l[3];
	}
}
