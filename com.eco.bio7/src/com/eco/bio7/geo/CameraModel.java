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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataset;

import ij.ImagePlus;
import ij.ImageStack;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;

/**
 * The model of a frame camera (e.g., of a quadcopter): the lens with radial and
 * tangential distortion (Brown-Conrady, the convention of OpenCV), the position
 * and the view direction (yaw from north, pitch from the horizon, -90 = nadir,
 * roll). A pixel is projected to the ground (a plane or a terrain model), a
 * ground point into the image. Pixel coordinates are those of GDAL (0, 0 = the
 * upper left corner of the first pixel).
 */
public final class CameraModel {

	/**
	 * The lens: the focal lengths and the principal point in pixels and the
	 * distortion. BROWN: the radial (k1, k2, k3) and tangential (p1, p2)
	 * distortion of normalized coordinates (OpenCV). The radial models of Lensfun
	 * with the radius in units of {@code unit} pixels: POLY3 (k1: rd = ru (1 - k1 +
	 * k1 ru^2)), POLY5 (k1, k2: rd = ru (1 + k1 ru^2 + k2 ru^4)), PTLENS (k1, k2,
	 * k3 = a, b, c: rd = ru (a ru^3 + b ru^2 + c ru + 1 - a - b - c)).
	 */
	public record Lens(double fx, double fy, double cx, double cy, double k1, double k2, double k3, double p1, double p2, int model, double unit) {

		public static final int BROWN = 0, POLY3 = 1, POLY5 = 2, PTLENS = 3;

		/** A lens with the distortion of OpenCV. */
		public Lens(double fx, double fy, double cx, double cy, double k1, double k2, double k3, double p1, double p2) {
			this(fx, fy, cx, cy, k1, k2, k3, p1, p2, BROWN, Double.NaN);
		}

		/** The distorted position of normalized image coordinates. */
		public double[] distort(double x, double y) {
			if (model != BROWN) {
				double ru = Math.hypot(x, y) * fx / unit, ru2 = ru * ru;
				double factor = switch (model) {
				case POLY3 -> 1 - k1 + k1 * ru2;
				case POLY5 -> 1 + k1 * ru2 + k2 * ru2 * ru2;
				default -> k1 * ru2 * ru + k2 * ru2 + k3 * ru + 1 - k1 - k2 - k3;
				};
				return new double[] { x * factor, y * factor };
			}
			double r2 = x * x + y * y, radial = 1 + r2 * (k1 + r2 * (k2 + r2 * k3));
			return new double[] { x * radial + 2 * p1 * x * y + p2 * (r2 + 2 * x * x), y * radial + p1 * (r2 + 2 * y * y) + 2 * p2 * x * y };
		}

		/** The pixel of normalized (undistorted) image coordinates. */
		public double[] toPixel(double x, double y) {
			double[] d = distort(x, y);
			return new double[] { fx * d[0] + cx, fy * d[1] + cy };
		}

		/** The normalized (undistorted) image coordinates of a pixel (iterative inversion of the distortion). */
		public double[] toNormalized(double u, double v) {
			double xd = (u - cx) / fx, yd = (v - cy) / fy, x = xd, y = yd;
			for (int i = 0; i < 100; i++) {
				double[] d = distort(x, y);
				double ex = d[0] - xd, ey = d[1] - yd;
				x -= ex;
				y -= ey;
				if (Math.abs(ex) + Math.abs(ey) < 1e-12) {
					break;
				}
			}
			return new double[] { x, y };
		}

		/**
		 * True if every pixel of an image of this size has a viewing direction: the
		 * distortion is inverted at the corners and edges (strong or unsuitable
		 * coefficients fold the model back, so the outer pixels have none).
		 */
		public boolean covers(int w, int h) {
			for (int i = 0; i <= 8; i++) {
				double t = i / 8.0;
				for (double[] q : new double[][] { { t * w, 0 }, { t * w, h }, { 0, t * h }, { w, t * h } }) {
					double[] n = toNormalized(q[0], q[1]), p = toPixel(n[0], n[1]);
					if (!(Math.abs(p[0] - q[0]) < 0.01 && Math.abs(p[1] - q[1]) < 0.01)) {
						return false;
					}
				}
			}
			return true;
		}

		/** True if the lens has a distortion. */
		public boolean distorted() {
			return k1 != 0 || k2 != 0 || k3 != 0 || p1 != 0 || p2 != 0;
		}
	}

	/** The height of the terrain at a map position (NaN outside). */
	public interface Terrain {
		double height(double x, double y);
	}

	/** A plane at a height. */
	public record Flat(double z) implements Terrain {
		@Override
		public double height(double x, double y) {
			return z;
		}
	}

	/** A terrain model on a grid (geotransform without rotation), bilinear. */
	public record Grid(float[] z, int w, int h, double[] gt, double min, double max) implements Terrain {

		public static Grid of(ImageProcessor ip, double[] gt) {
			float[] z = (float[]) ip.convertToFloat().getPixels();
			double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
			for (float v : z) {
				if (!Float.isNaN(v)) {
					min = Math.min(min, v);
					max = Math.max(max, v);
				}
			}
			return new Grid(z, ip.getWidth(), ip.getHeight(), gt, min, max);
		}

		@Override
		public double height(double x, double y) {
			double c = (x - gt[0]) / gt[1] - 0.5, r = (y - gt[3]) / gt[5] - 0.5;
			int i = (int) Math.floor(c), j = (int) Math.floor(r);
			if (i < 0 || j < 0 || i + 1 >= w || j + 1 >= h) {
				return Double.NaN;
			}
			double tx = c - i, ty = r - j;
			double a = z[j * w + i], b = z[j * w + i + 1], cc = z[(j + 1) * w + i], d = z[(j + 1) * w + i + 1];
			return (a * (1 - tx) + b * tx) * (1 - ty) + (cc * (1 - tx) + d * tx) * ty;
		}

		double cell() {
			return Math.max(Math.abs(gt[1]), Math.abs(gt[5]));
		}
	}

	private final Lens lens;
	private final double[] c, right, down, forward;

	/**
	 * @param lens  the lens
	 * @param x     the position of the camera (map units, e.g. UTM)
	 * @param y     the position of the camera
	 * @param z     the height of the camera (same units and datum as the terrain)
	 * @param yaw   the view direction in degrees clockwise from the grid north
	 * @param pitch the angle above the horizon in degrees (-90 = nadir)
	 * @param roll  the rotation about the view direction in degrees (positive:
	 *              the right side of the image down)
	 */
	public CameraModel(Lens lens, double x, double y, double z, double yaw, double pitch, double roll) {
		this.lens = lens;
		c = new double[] { x, y, z };
		double ps = Math.toRadians(yaw), th = Math.toRadians(pitch), ph = Math.toRadians(roll);
		double[] f = { Math.sin(ps) * Math.cos(th), Math.cos(ps) * Math.cos(th), Math.sin(th) };
		double[] r = { Math.cos(ps), -Math.sin(ps), 0 };
		double[] d = { Math.sin(th) * Math.sin(ps), Math.sin(th) * Math.cos(ps), -Math.cos(th) };
		forward = f;
		right = new double[3];
		down = new double[3];
		for (int i = 0; i < 3; i++) {
			right[i] = Math.cos(ph) * r[i] + Math.sin(ph) * d[i];
			down[i] = -Math.sin(ph) * r[i] + Math.cos(ph) * d[i];
		}
	}

	public Lens lens() {
		return lens;
	}

	/** The direction (unit vector in map coordinates, z up) of the ray of a pixel. */
	public double[] ray(double u, double v) {
		double[] n = lens.toNormalized(u, v);
		double[] dir = new double[3];
		for (int i = 0; i < 3; i++) {
			dir[i] = n[0] * right[i] + n[1] * down[i] + forward[i];
		}
		double len = Math.sqrt(dir[0] * dir[0] + dir[1] * dir[1] + dir[2] * dir[2]);
		for (int i = 0; i < 3; i++) {
			dir[i] /= len;
		}
		return dir;
	}

	/** The pixel of a map point (null behind the camera). */
	public double[] toPixel(double x, double y, double z) {
		double[] w = { x - c[0], y - c[1], z - c[2] };
		double zc = dot(w, forward);
		if (zc <= 0) {
			return null;
		}
		return lens.toPixel(dot(w, right) / zc, dot(w, down) / zc);
	}

	/** The map point {x, y, z} of a pixel on the terrain (null if the ray misses it, e.g. above the horizon). */
	public double[] ground(double u, double v, Terrain t, double maxDistance) {
		double[] dir = ray(u, v);
		if (dir[2] > -1e-6) {
			return null;
		}
		if (t instanceof Flat f) {
			double d = (f.z() - c[2]) / dir[2];
			return d <= 0 || d > maxDistance ? null : at(dir, d, f.z());
		}
		Grid g = (Grid) t;
		double hor = Math.hypot(dir[0], dir[1]);
		double ds = g.cell() * 0.5 / Math.max(hor, 0.05);
		double d0 = Math.max(0, (c[2] - g.max()) / -dir[2]), d1 = Math.min(maxDistance, (c[2] - g.min()) / -dir[2] + ds);
		double prev = Double.NaN;
		for (double d = d0; d <= d1; d += ds) {
			double[] p = at(dir, d, 0);
			double h = g.height(p[0], p[1]);
			if (Double.isNaN(h)) {
				prev = Double.NaN;
				continue;
			}
			if (p[2] <= h) {
				if (Double.isNaN(prev)) {
					return d == d0 ? withHeight(p, h) : null;
				}
				double a = prev, b = d;
				for (int i = 0; i < 40; i++) {
					double m = (a + b) / 2;
					double[] q = at(dir, m, 0);
					double hq = g.height(q[0], q[1]);
					if (Double.isNaN(hq) || q[2] <= hq) {
						b = m;
					} else {
						a = m;
					}
				}
				double[] q = at(dir, b, 0);
				return withHeight(q, g.height(q[0], q[1]));
			}
			prev = d;
		}
		return null;
	}

	private double[] at(double[] dir, double d, double unused) {
		return new double[] { c[0] + d * dir[0], c[1] + d * dir[1], c[2] + d * dir[2] };
	}

	private static double[] withHeight(double[] p, double h) {
		return new double[] { p[0], p[1], Double.isNaN(h) ? p[2] : h };
	}

	private static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	/** The image without the lens distortion (same size and principal point, bilinear; all slices). */
	public static ImagePlus undistort(ImagePlus imp, Lens lens) {
		int w = imp.getWidth(), h = imp.getHeight();
		/* The source position of each pixel center */
		float[] sx = new float[w * h], sy = new float[w * h];
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				double[] p = lens.toPixel((x + 0.5 - lens.cx()) / lens.fx(), (y + 0.5 - lens.cy()) / lens.fy());
				sx[y * w + x] = (float) (p[0] - 0.5);
				sy[y * w + x] = (float) (p[1] - 0.5);
			}
		}
		ImageStack in = imp.getStack(), out = new ImageStack(w, h);
		for (int s = 1; s <= in.getSize(); s++) {
			ImageProcessor ip = in.getProcessor(s);
			/* Indexed colors (e.g., a PNG with a palette): interpolating the indices would mix unrelated colors */
			if (ip instanceof ij.process.ByteProcessor && ip.isColorLut() && !ip.isPseudoColorLut()) {
				ip = ip.convertToRGB();
			}
			ImageProcessor op = ip.createProcessor(w, h);
			ip.setInterpolationMethod(ImageProcessor.BILINEAR);
			boolean rgb = ip instanceof ColorProcessor;
			for (int i = 0; i < w * h; i++) {
				double x = sx[i], y = sy[i];
				if (x < -0.5 || y < -0.5 || x > w - 0.5 || y > h - 0.5) {
					continue;
				}
				if (rgb) {
					op.set(i, ((ColorProcessor) ip).getInterpolatedRGBPixel(x, y));
				} else {
					op.setf(i, (float) ip.getInterpolatedPixel(x, y));
				}
			}
			out.addSlice(in.getSliceLabel(s), op);
		}
		ImagePlus r = new ImagePlus(imp.getTitle().replaceAll("\\.[A-Za-z0-9]+$", "") + "_undistorted", out);
		r.setDimensions(imp.getNChannels(), imp.getNSlices(), imp.getNFrames());
		return imp.isComposite() ? new ij.CompositeImage(r, ((ij.CompositeImage) imp).getMode()) : r;
	}

	/* ---------------------------------------------------------------- metadata */

	private static final Pattern XMP_VALUE = Pattern.compile("(?:drone-dji|drone-parrot|Camera):(\\w+)\\s*(?:=\\s*\"([^\"]*)\"|>([^<]*)<)");

	/**
	 * The camera values of a photo: EXIF (GDAL) and the XMP of drones (DJI,
	 * Parrot). Keys: width, height, lon, lat, gpsAltitude, relativeAltitude,
	 * absoluteAltitude, yaw, pitch, roll, focal35, focalMm, and of a DJI
	 * calibration fx, fy, cx, cy, k1, k2, p1, p2, k3 (pixels of the image), dewarped
	 * (1 if the image is already without distortion), model (make and model),
	 * make, cameraModel, lens.
	 */
	public static Map<String, String> readMetadata(Path file) throws IOException {
		Map<String, String> m = new LinkedHashMap<>();
		Map<String, String> exif;
		try (GdalDataset ds = Gdal.open(file.toString())) {
			m.put("width", Integer.toString(ds.width()));
			m.put("height", Integer.toString(ds.height()));
			exif = ds.metadata(null);
		}
		double lat = dms(exif.get("EXIF_GPSLatitude")), lon = dms(exif.get("EXIF_GPSLongitude"));
		if (!Double.isNaN(lat) && !Double.isNaN(lon)) {
			m.put("lat", num(exif.getOrDefault("EXIF_GPSLatitudeRef", "N").trim().startsWith("S") ? -lat : lat));
			m.put("lon", num(exif.getOrDefault("EXIF_GPSLongitudeRef", "E").trim().startsWith("W") ? -lon : lon));
		}
		put(m, "gpsAltitude", first(exif.get("EXIF_GPSAltitude")));
		put(m, "focalMm", first(exif.get("EXIF_FocalLength")));
		put(m, "focal35", first(exif.get("EXIF_FocalLengthIn35mmFilm")));
		if (exif.get("EXIF_Model") != null) {
			String make = exif.getOrDefault("EXIF_Make", "").trim(), model = exif.get("EXIF_Model").trim();
			m.put("model", model.toLowerCase(java.util.Locale.ROOT).startsWith(make.toLowerCase(java.util.Locale.ROOT)) ? model : (make + " " + model).trim());
			m.put("make", exif.getOrDefault("EXIF_Make", "").trim());
			m.put("cameraModel", exif.get("EXIF_Model").trim());
		}
		if (exif.get("EXIF_LensModel") != null && !exif.get("EXIF_LensModel").isBlank()) {
			m.put("lens", exif.get("EXIF_LensModel").trim());
		}
		String xmp = xmp(file);
		if (xmp != null) {
			Map<String, String> x = new LinkedHashMap<>();
			Matcher mt = XMP_VALUE.matcher(xmp);
			while (mt.find()) {
				x.putIfAbsent(mt.group(1), (mt.group(2) != null ? mt.group(2) : mt.group(3)).trim());
			}
			/* DJI (GpsLongtitude: the spelling of older models), Parrot */
			put(m, "lat", x.get("GpsLatitude"));
			put(m, "lon", x.containsKey("GpsLongitude") ? x.get("GpsLongitude") : x.get("GpsLongtitude"));
			put(m, "relativeAltitude", x.get("RelativeAltitude"));
			put(m, "absoluteAltitude", x.get("AbsoluteAltitude"));
			put(m, "yaw", firstOf(x, "GimbalYawDegree", "CameraYawDegree", "FlightYawDegree"));
			put(m, "pitch", firstOf(x, "GimbalPitchDegree", "CameraPitchDegree"));
			put(m, "roll", firstOf(x, "GimbalRollDegree", "CameraRollDegree"));
			put(m, "dewarped", x.get("DewarpFlag"));
			dewarpData(m, x);
		}
		return m;
	}

	/* DJI: "date;fx,fy,cx,cy,k1,k2,p1,p2,k3", cx and cy relative to the calibrated optical center */
	private static void dewarpData(Map<String, String> m, Map<String, String> x) {
		String d = x.get("DewarpData");
		if (d == null) {
			return;
		}
		String[] v = d.substring(d.indexOf(';') + 1).split(",");
		if (v.length < 9) {
			return;
		}
		try {
			double[] p = new double[9];
			for (int i = 0; i < 9; i++) {
				p[i] = Double.parseDouble(v[i].trim());
			}
			double w = Double.parseDouble(m.get("width")), h = Double.parseDouble(m.get("height"));
			double ox = x.get("CalibratedOpticalCenterX") != null ? Double.parseDouble(x.get("CalibratedOpticalCenterX")) : w / 2;
			double oy = x.get("CalibratedOpticalCenterY") != null ? Double.parseDouble(x.get("CalibratedOpticalCenterY")) : h / 2;
			/* The calibration is for the full sensor: scaled to the size of the image */
			double s = w / (2 * ox);
			m.put("fx", num(p[0] * s));
			m.put("fy", num(p[1] * s));
			m.put("cx", num((ox + p[2]) * s));
			m.put("cy", num((oy + p[3]) * s));
			m.put("k1", num(p[4]));
			m.put("k2", num(p[5]));
			m.put("p1", num(p[6]));
			m.put("p2", num(p[7]));
			m.put("k3", num(p[8]));
		} catch (NumberFormatException e) {
			/* No calibration */
		}
	}

	/* The XMP packet of the file (in the first megabytes of a JPEG or TIFF) */
	private static String xmp(Path file) throws IOException {
		byte[] b;
		try (InputStream in = Files.newInputStream(file)) {
			b = in.readNBytes(4 << 20);
		}
		String s = new String(b, StandardCharsets.ISO_8859_1);
		int i = s.indexOf("<x:xmpmeta");
		if (i < 0) {
			return null;
		}
		int j = s.indexOf("</x:xmpmeta>", i);
		return new String(b, i, (j < 0 ? s.length() : j) - i, StandardCharsets.UTF_8);
	}

	/* "(50) (59) (45.6)" of GDAL as degrees */
	private static double dms(String s) {
		if (s == null) {
			return Double.NaN;
		}
		Matcher m = Pattern.compile("\\(([-0-9.eE]+)\\)").matcher(s);
		double v = 0, f = 1;
		int n = 0;
		while (m.find() && n < 3) {
			v += Double.parseDouble(m.group(1)) * f;
			f /= 60;
			n++;
		}
		return n == 0 ? Double.NaN : v;
	}

	private static String first(String s) {
		if (s == null) {
			return null;
		}
		Matcher m = Pattern.compile("[-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?").matcher(s);
		return m.find() ? m.group() : null;
	}

	private static String firstOf(Map<String, String> x, String... keys) {
		for (String k : keys) {
			if (x.get(k) != null) {
				return x.get(k);
			}
		}
		return null;
	}

	private static void put(Map<String, String> m, String key, String value) {
		if (value != null && !value.isBlank()) {
			try {
				m.put(key, num(Double.parseDouble(value.trim().replace("+", ""))));
			} catch (NumberFormatException e) {
				/* Not a number */
			}
		}
	}

	/* ---------------------------------------------------------------- calibration file */

	/**
	 * A camera calibration in the YAML format of OpenCV (image_width, image_height, camera_matrix,
	 * distortion_coefficients k1, k2, p1, p2[, k3]), e.g., from the calibration sample of OpenCV or
	 * a checkerboard calibration with BoofCV.
	 *
	 * @param lens  the lens scaled to the photo, the principal point from the upper left image corner
	 *              (OpenCV: from the center of the first pixel)
	 * @param rms   the reprojection error of the calibration in pixels of the calibration images (NaN: unknown)
	 */
	public record Calibration(Lens lens, int width, int height, double rms) {
	}

	private static final Pattern CAL_WIDTH = Pattern.compile("(?m)^\\s*image_width\\s*:\\s*(\\d+)");
	private static final Pattern CAL_HEIGHT = Pattern.compile("(?m)^\\s*image_height\\s*:\\s*(\\d+)");
	private static final Pattern CAL_RMS = Pattern.compile("(?m)^\\s*avg_reprojection_error\\s*:\\s*([-+0-9.eE]+)");

	/**
	 * Reads a camera calibration of OpenCV (YAML) for a photo of the given size (the calibration
	 * images may have another size with the same aspect ratio).
	 */
	public static Calibration readCalibration(Path file, int width, int height) throws IOException {
		return parseCalibration(Files.readString(file, StandardCharsets.UTF_8), width, height);
	}

	/**
	 * A camera calibration of OpenCV (the text of a YAML file, e.g., from the clipboard) for a photo
	 * of the given size.
	 *
	 * @throws IOException if the text is not a calibration or does not fit the photo
	 */
	public static Calibration parseCalibration(String s, int width, int height) throws IOException {
		double[] k, d;
		try {
			k = matrix(s, "camera_matrix");
			d = matrix(s, "distortion_coefficients");
		} catch (NumberFormatException e) {
			throw new IOException("The calibration contains a value that is not a number: " + e.getMessage());
		}
		Matcher w = CAL_WIDTH.matcher(s), h = CAL_HEIGHT.matcher(s), r = CAL_RMS.matcher(s);
		if (k == null || k.length != 9 || d == null || d.length < 4 || !w.find() || !h.find()) {
			throw new IOException("Not a camera calibration of OpenCV (YAML with image_width, image_height, camera_matrix, distortion_coefficients).");
		}
		for (int i = 5; i < d.length; i++) {
			if (d[i] != 0) {
				throw new IOException("The rational or thin prism distortion (coefficient " + (i + 1) + ") is not supported.");
			}
		}
		int cw = Integer.parseInt(w.group(1)), ch = Integer.parseInt(h.group(1));
		double sx = (double) width / cw, sy = (double) height / ch;
		if (Math.abs(sx / sy - 1) > 0.01) {
			throw new IOException("The calibration is for images of " + cw + " x " + ch + " pixels, another aspect ratio than the photo (" + width + " x " + height + ").");
		}
		Lens lens = new Lens(k[0] * sx, k[4] * sy, (k[2] + 0.5) * sx, (k[5] + 0.5) * sy, d[0], d[1], d.length > 4 ? d[4] : 0, d[2], d[3]);
		return new Calibration(lens, cw, ch, r.find() ? Double.parseDouble(r.group(1)) : Double.NaN);
	}

	/* the data of an OpenCV matrix: "name: !!opencv-matrix ... data: [ ... ]" */
	private static double[] matrix(String s, String name) {
		Matcher m = Pattern.compile("(?s)(?m:^)\\s*" + name + "\\s*:.*?data\\s*:\\s*\\[([^\\]]*)\\]").matcher(s);
		if (!m.find()) {
			return null;
		}
		String[] parts = m.group(1).trim().split("[\\s,]+");
		double[] v = new double[parts.length];
		for (int i = 0; i < parts.length; i++) {
			v[i] = Double.parseDouble(parts[i]);
		}
		return v;
	}

	static String num(double v) {
		return v == Math.rint(v) && Math.abs(v) < 1e9 ? Long.toString((long) v) : Double.toString(v);
	}
}
