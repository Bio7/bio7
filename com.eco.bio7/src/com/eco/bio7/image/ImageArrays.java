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
package com.eco.bio7.image;

import java.util.LinkedHashMap;
import java.util.Map;

import ij.CompositeImage;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.plugin.HyperStackConverter;
import ij.process.ByteProcessor;
import ij.process.ColorProcessor;
import ij.process.DoubleProcessor;
import ij.process.FloatProcessor;
import ij.process.ImageProcessor;
import ij.process.ShortProcessor;

/**
 * Stacks and hyperstacks as one array of all planes (for R and Python). The
 * order of the values is that of ImageJ: x, y, channel, slice (z), frame (t),
 * the first the fastest. In R an array with dim c(width, height, channels,
 * slices, frames), in numpy an array with the shape (frames, slices, channels,
 * height, width): both the same order of the values. An RGB image has the
 * colours as a dimension of 3: in R after height (planes of red, green and
 * blue), in numpy the last one.
 */
public final class ImageArrays {

	private ImageArrays() {
	}

	/** The values of the planes of an image and its dimensions. */
	public record Planes(Object data, int width, int height, int channels, int slices, int frames, boolean rgb) {

		public int planes() {
			return channels * slices * frames;
		}

		/* A hyperstack: channels or frames (a stack of slices only is a plain stack) */
		public boolean hyper() {
			return channels > 1 || frames > 1;
		}
	}

	/**
	 * The channels, slices and frames of an image (a stack with inconsistent
	 * dimensions: its slices).
	 */
	public static int[] dimensions(ImagePlus imp) {
		int c = imp.getNChannels(), z = imp.getNSlices(), t = imp.getNFrames();
		if (c * z * t != imp.getStackSize()) {
			return new int[] { 1, imp.getStackSize(), 1 };
		}
		return new int[] { c, z, t };
	}

	/**
	 * All planes of an image in the type of the transfer: 0 double (double[], the
	 * exact values of 32 and 64 bit), 1 integer (int[], rounded), 2 byte (byte[],
	 * limited to 0-255), 3 RGB (byte[], the colours as planes: planar true, else
	 * per pixel). An RGB image in the types 0-2: its luminance.
	 */
	public static Planes planes(ImagePlus imp, int type, boolean planar) {
		ImageStack stack = imp.getStack();
		int w = imp.getWidth(), h = imp.getHeight(), plane = w * h;
		int[] d = dimensions(imp);
		int n = stack.getSize();
		boolean rgb = type == 3;
		long size = (long) n * plane * (rgb ? 3 : 1);
		if (size > Integer.MAX_VALUE - 16) {
			throw new IllegalArgumentException("The image is too large for one array (" + size + " values): please transfer a part (e.g., Image > Duplicate)");
		}
		Object data;
		switch (type) {
		case 1 -> {
			int[] v = new int[(int) size];
			for (int k = 0; k < n; k++) {
				ImageProcessor ip = ImageMethods.luminance(stack.getProcessor(k + 1), 0);
				for (int i = 0, o = k * plane; i < plane; i++) {
					v[o + i] = ip instanceof FloatProcessor || ip instanceof DoubleProcessor ? (int) Math.round(value(ip, i)) : ip.get(i);
				}
			}
			data = v;
		}
		case 2 -> {
			byte[] v = new byte[(int) size];
			for (int k = 0; k < n; k++) {
				ImageProcessor ip = ImageMethods.luminance(stack.getProcessor(k + 1), 0);
				for (int i = 0, o = k * plane; i < plane; i++) {
					double x = ip instanceof FloatProcessor || ip instanceof DoubleProcessor ? value(ip, i) : ip.get(i);
					v[o + i] = (byte) (Double.isNaN(x) ? 0 : Math.max(0, Math.min(255, Math.round(x))));
				}
			}
			data = v;
		}
		case 3 -> {
			byte[] v = new byte[(int) size];
			for (int k = 0; k < n; k++) {
				ImageProcessor ip = stack.getProcessor(k + 1);
				int[] px = (int[]) (ip instanceof ColorProcessor ? ip : ip.duplicate().convertToRGB()).getPixels();
				int o = k * plane * 3;
				for (int i = 0; i < plane; i++) {
					int c = px[i];
					if (planar) {
						v[o + i] = (byte) (c >> 16);
						v[o + plane + i] = (byte) (c >> 8);
						v[o + 2 * plane + i] = (byte) c;
					} else {
						v[o + 3 * i] = (byte) (c >> 16);
						v[o + 3 * i + 1] = (byte) (c >> 8);
						v[o + 3 * i + 2] = (byte) c;
					}
				}
			}
			data = v;
		}
		default -> {
			double[] v = new double[(int) size];
			for (int k = 0; k < n; k++) {
				ImageProcessor ip = ImageMethods.luminance(stack.getProcessor(k + 1), 0);
				if (ip instanceof DoubleProcessor) {
					System.arraycopy((double[]) ip.getPixels(), 0, v, k * plane, plane);
				} else {
					for (int i = 0, o = k * plane; i < plane; i++) {
						v[o + i] = ip instanceof FloatProcessor ? ip.getf(i) : ip.get(i);
					}
				}
			}
			data = v;
		}
		}
		return new Planes(data, w, h, d[0], d[1], d[2], rgb);
	}

	private static double value(ImageProcessor ip, int i) {
		return ip instanceof DoubleProcessor dp ? ((double[]) dp.getPixels())[i] : ip.getf(i);
	}

	/**
	 * The dimensions of the array in R (width and height first): one image (w, h),
	 * a stack (w, h, slices), a hyperstack (w, h, channels, slices, frames); RGB
	 * with 3 after the height.
	 */
	public static int[] rDim(Planes p) {
		java.util.List<Integer> d = new java.util.ArrayList<>(java.util.List.of(p.width(), p.height()));
		if (p.rgb()) {
			d.add(3);
		}
		if (p.hyper()) {
			d.addAll(java.util.List.of(p.channels(), p.slices(), p.frames()));
		} else if (p.planes() > 1) {
			d.add(p.planes());
		}
		return d.stream().mapToInt(Integer::intValue).toArray();
	}

	/**
	 * The shape of the numpy array (height and width last): one image (h, w), a
	 * stack (slices, h, w), a hyperstack (frames, slices, channels, h, w); RGB
	 * with 3 at the end.
	 */
	public static int[] numpyShape(Planes p) {
		java.util.List<Integer> d = new java.util.ArrayList<>();
		if (p.hyper()) {
			d.addAll(java.util.List.of(p.frames(), p.slices(), p.channels()));
		} else if (p.planes() > 1) {
			d.add(p.planes());
		}
		d.add(p.height());
		d.add(p.width());
		if (p.rgb()) {
			d.add(3);
		}
		return d.stream().mapToInt(Integer::intValue).toArray();
	}

	/**
	 * The information of an image for R and Python (imageInfo): the dimensions,
	 * the calibration and the title.
	 */
	public static Map<String, Object> info(ImagePlus imp) {
		int[] d = dimensions(imp);
		Calibration cal = imp.getCalibration();
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("title", imp.getTitle());
		m.put("width", imp.getWidth());
		m.put("height", imp.getHeight());
		m.put("channels", d[0]);
		m.put("slices", d[1]);
		m.put("frames", d[2]);
		m.put("bitDepth", imp.getBitDepth());
		m.put("pixelWidth", cal.pixelWidth);
		m.put("pixelHeight", cal.pixelHeight);
		m.put("pixelDepth", cal.pixelDepth);
		m.put("unit", cal.getUnit());
		m.put("frameInterval", cal.frameInterval);
		m.put("timeUnit", cal.getTimeUnit());
		return m;
	}

	/**
	 * An image of planes in the order of ImageJ (the values of all planes one
	 * after the other): channels * slices * frames planes; more than one channel
	 * or frame (or channels and slices) gives a hyperstack (composite with
	 * channels). bitDepth: 8, 16, 32, 64 or 24 (RGB: values of the colours,
	 * planar or per pixel). values(i): the value i (of all planes).
	 */
	public static ImagePlus image(String title, int w, int h, int c, int z, int t, int bitDepth, boolean planar, java.util.function.IntToDoubleFunction values) {
		int plane = w * h, n = c * z * t;
		ImageStack stack = new ImageStack(w, h);
		for (int k = 0; k < n; k++) {
			int o = k * plane * (bitDepth == 24 ? 3 : 1);
			ImageProcessor ip;
			switch (bitDepth) {
			case 24 -> {
				int[] px = new int[plane];
				for (int i = 0; i < plane; i++) {
					int r, g, b;
					if (planar) {
						r = clamp(values.applyAsDouble(o + i));
						g = clamp(values.applyAsDouble(o + plane + i));
						b = clamp(values.applyAsDouble(o + 2 * plane + i));
					} else {
						r = clamp(values.applyAsDouble(o + 3 * i));
						g = clamp(values.applyAsDouble(o + 3 * i + 1));
						b = clamp(values.applyAsDouble(o + 3 * i + 2));
					}
					px[i] = 0xff000000 | r << 16 | g << 8 | b;
				}
				ip = new ColorProcessor(w, h, px);
			}
			case 8 -> {
				byte[] px = new byte[plane];
				for (int i = 0; i < plane; i++) {
					px[i] = (byte) clamp(values.applyAsDouble(o + i));
				}
				ip = new ByteProcessor(w, h, px);
			}
			case 16 -> {
				short[] px = new short[plane];
				for (int i = 0; i < plane; i++) {
					double v = values.applyAsDouble(o + i);
					px[i] = (short) (Double.isNaN(v) ? 0 : Math.max(0, Math.min(65535, Math.round(v))));
				}
				ip = new ShortProcessor(w, h, px, null);
			}
			case 64 -> {
				double[] px = new double[plane];
				for (int i = 0; i < plane; i++) {
					px[i] = values.applyAsDouble(o + i);
				}
				ip = new DoubleProcessor(w, h, px);
			}
			default -> {
				float[] px = new float[plane];
				for (int i = 0; i < plane; i++) {
					px[i] = (float) values.applyAsDouble(o + i);
				}
				ip = new FloatProcessor(w, h, px);
			}
			}
			stack.addSlice(null, ip);
		}
		ImagePlus imp = new ImagePlus(title, stack);
		if (n > 1 && (c > 1 || t > 1)) {
			imp = HyperStackConverter.toHyperStack(imp, c, z, t, "xyczt", c > 1 && bitDepth != 24 ? "composite" : "color");
		}
		if (imp instanceof CompositeImage ci) {
			for (int k = 1; k <= c; k++) {
				ci.setC(k);
				ci.resetDisplayRange();
			}
			ci.setC(1);
		} else {
			imp.resetDisplayRange();
		}
		return imp;
	}

	private static int clamp(double v) {
		return Double.isNaN(v) ? 0 : (int) Math.max(0, Math.min(255, Math.round(v)));
	}

	/**
	 * The channels, slices and frames of dimensions after width and height (R,
	 * also numpy in reverse): none: one image, one: slices, two: channels and
	 * slices, three: channels, slices and frames.
	 */
	public static int[] czt(int[] rest) {
		return switch (rest.length) {
		case 0 -> new int[] { 1, 1, 1 };
		case 1 -> new int[] { 1, rest[0], 1 };
		case 2 -> new int[] { rest[0], rest[1], 1 };
		case 3 -> new int[] { rest[0], rest[1], rest[2] };
		default -> throw new IllegalArgumentException("An array with at most 5 dimensions (x, y, channels, slices, frames) is expected (" + (rest.length + 2) + " dimensions)");
		};
	}
}
