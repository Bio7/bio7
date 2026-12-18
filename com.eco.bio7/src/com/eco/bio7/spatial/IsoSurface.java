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
package com.eco.bio7.spatial;

import java.awt.image.ColorModel;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.jogamp.common.nio.Buffers;
import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;

import ij.CompositeImage;
import ij.IJ;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.plugin.LutLoader;
import ij.process.ColorProcessor;
import ij.process.ImageProcessor;
import ij.process.LUT;

/**
 * Creates and renders an iso surface of an ImageJ stack. The surface is
 * extracted with the Surface Nets algorithm (smoother and more regular than
 * marching cubes) from the (Gaussian smoothed) stack, the vertices are shared
 * by the faces and the mesh is smoothed with the Taubin method (without
 * shrinking). The surface is rendered with vertex buffers, smooth normals and a
 * head light and can be exported as a Wavefront *.obj file.
 */
public class IsoSurface {

	/* The 12 edges of a cell (corner indices, bit 0 = x, bit 1 = y, bit 2 = z)! */
	private static final int[][] CELL_EDGES = { { 0, 1 }, { 2, 3 }, { 4, 5 }, { 6, 7 }, { 0, 2 }, { 1, 3 }, { 4, 6 },
			{ 5, 7 }, { 0, 4 }, { 1, 5 }, { 2, 6 }, { 3, 7 } };
	private static final float[] DEFAULT_COLOR = { 0.85f, 0.78f, 0.66f };
	/* Viridis (used if no color LUT is available)! */
	private static final int[] VIRIDIS = { 0x440154, 0x3b528b, 0x21918c, 0x5ec962, 0xfde725 };

	/** One color (the selected color or the LUT color at the iso value). */
	public static final int COLOR_SINGLE = 0;
	/** The intensity of the stack (or of a color channel) inside of the surface (LUT). */
	public static final int COLOR_INTENSITY = 1;
	/** The depth (z position) of the surface (LUT). */
	public static final int COLOR_DEPTH = 2;
	/** The displayed colors of the image inside of the surface (RGB, composite or LUT colors). */
	public static final int COLOR_IMAGE = 3;

	/* The (reduced) stack */
	private float[] data;
	/*
	 * The selected values of a stack (see setSelection) and the selection of the
	 * loaded stack (resolved, e.g., the threshold of the image); with a selection
	 * data is the field of the selection and rawData the values of the stack
	 */
	private ValueSelection selection = ValueSelection.ALL;
	private ValueSelection activeSelection = ValueSelection.ALL;
	private float[] rawData;
	/*
	 * The removed parts of the surface (cut open, see removeSurface): voxels of
	 * the stack (keys of the positions), the operations for undo / redo and the
	 * hidden triangles of the displayed mesh
	 */
	private final java.util.Set<Long> removedVoxels = new java.util.HashSet<>();
	private final java.util.ArrayDeque<long[]> removedUndo = new java.util.ArrayDeque<>();
	private final java.util.ArrayDeque<long[]> removedRedo = new java.util.ArrayDeque<>();
	private java.util.Set<Long> removing;
	private int removedVersion;
	private java.util.BitSet hiddenTriangles;
	private int nx;
	private int ny;
	private int nz;
	private float stepX = 1;
	private float stepY = 1;
	private double stepZ = 1; // with the calibrated voxel depth (double: the exact calibration)
	/* The depth of a voxel relative to its width (the calibration of the stack) */
	private double voxelDepth = 1;
	/* The resolution of the measured surface (1 = the voxels of the stack, 2 - 4 = an upsampled stack) */
	private int measureResolution = 1;
	/* The largest number of voxels of an upsampled stack for the measurements */
	private static final long MAX_MEASURE_VOXELS = 256L * 1024 * 1024;
	private float width;
	private float height;
	private float depth;
	private double displayMin;
	private double displayMax;
	private double pixelSize = 1;
	private String unit = "pixel";
	private ImagePlus image;
	private ColorModel lut;

	/* The mesh in voxel coordinates and the baked world coordinates */
	private float[] meshVertices;
	private int[] meshTriangles;
	private float[] positions;
	private float[] normals;
	private int[] indices;
	private boolean bakedFlip;

	/* OpenGL */
	private final int[] buffers = new int[4];
	private boolean hasBuffers = false;
	private boolean hasColorBuffer = false;
	private boolean upload = false;
	private int indexCount = 0;

	/* Settings */
	private boolean show = true;
	private double isoValue = 128;
	private float smoothing = 0f;
	private int meshSmoothing = 5;
	private int maxSize = 256;
	/* An imported mesh (see setMesh): no voxel data, the colors of the file and the origin */
	private boolean meshOnly = false;
	private float[] meshFileColors;
	private String meshName;
	private double[] meshOrigin;
	/* The display is reduced to maxSize only if enabled (the measurements use the full resolution) */
	private boolean reduceDisplay = false;
	/* The full resolution surface for the measurements (see getMeasurementData) and its state */
	private MeasureData fullData;
	private Object fullKey;
	/*
	 * The smoothed values of the displayed surface: a change of the iso value (or of
	 * the mesh smoothing, the cut) doesn't smooth the stack again. The values (the
	 * array of data) and the smoothing they belong to. Soft references: freed by
	 * the garbage collector before the memory runs out.
	 */
	private float[] smoothSource;
	private float smoothSigma;
	private java.lang.ref.SoftReference<float[]> smoothField;
	/* The same for the measured surface (see getMeasurementData): the key without the iso value, the mesh smoothing, the cut */
	private List<Object> fullPrepareKey;
	private java.lang.ref.SoftReference<float[]> fullSmoothField;
	private float zScale = 1.0f;
	private float opacity = 1.0f;
	private boolean headLight = true;
	/* The triangles of the surface as lines over the surface */
	private volatile boolean wireframe;
	private float[] wireframeColor = { 0.1f, 0.1f, 0.1f };
	private boolean lutColor = true;
	private float[] color = DEFAULT_COLOR.clone();

	/* The vertex colors */
	private int colorMode = COLOR_SINGLE;
	private int colorChannel = 0;
	private float[] colorData;
	/*
	 * The stored values are value - valueOffset (64-bit stacks: the minimum of the
	 * stack, else 0), so the float values keep the precision of the contrast also
	 * for large values; colorOffset is the offset of the color values!
	 */
	private double valueOffset = 0;
	private double colorOffset = 0;
	private int[] imageColors; // The displayed colors (RGB) of the stack
	private double colorMin;
	private double colorMax = 255;
	private ColorModel colorLut;
	private float[] vertexColors;
	/* The opacity of a vertex (opacity mapping of the transfer function) or null */
	private float[] vertexAlpha;
	private TransferFunction transferFunction;
	/* The color table index (0 - 255) of every vertex (for the histogram) or null */
	private int[] vertexIndices;
	private boolean opacityMapping = false;
	private boolean colorsDirty = false;
	/* The colors of the measured objects (see Measurement3d) for the mesh or null */
	private float[] objectColors;
	private int[] objectColorsMesh;
	private boolean isoExplicit = false;
	/* A color array set with setColorData (kept by setData) */
	private boolean customColorData = false;
	private boolean customColorRange = false;
	private int[] customColorTable;
	private float colorSampleDepth = 1;

	/* The cut of the mesh (planes and mask) and the state of the last computation */
	private Clipping clipping;
	private Object computedClip;

	/* The background computation */
	private Thread worker;
	private boolean dirty = false;
	private Runnable updateListener;

	/**
	 * Loads a stack (the current channel and frame of a hyperstack) and computes
	 * the iso surface in the background. The default iso value is the threshold
	 * of the image (if set) or the center of the display range.
	 *
	 * @param imp the ImageJ image
	 * @return true if the stack has been loaded
	 */
	public boolean load(ImagePlus imp) {
		if (imp == null || imp.getProcessor() == null) {
			return false;
		}
		int w = imp.getWidth();
		int h = imp.getHeight();
		int d = imp.getNSlices();
		/* Reduced only if enabled (else the full resolution) */
		int limit = reduceDisplay ? maxSize : Math.max(w, Math.max(h, d));
		int sx = (w + limit - 1) / limit;
		int sy = (h + limit - 1) / limit;
		int sz = (d + limit - 1) / limit;
		int tw = (w + sx - 1) / sx;
		int th = (h + sy - 1) / sy;
		int td = (d + sz - 1) / sz;
		int channel = imp.getChannel();
		double offset = stackOffset(imp, channel);
		float[] raw = readChannel(imp, channel, sx, sy, sz, tw, th, td, offset);
		/* Only the selected values (e.g., the threshold of the image or labels): the field of the selection */
		ValueSelection active;
		synchronized (this) {
			active = selection.resolve(imp);
		}
		float[] values = active.isAll() ? raw : active.field(raw, offset);
		/* The values of another channel for the intensity colors! */
		int cc = colorChannel;
		boolean otherChannel = cc > 0 && cc != channel && cc <= imp.getNChannels();
		double otherOffset = otherChannel ? stackOffset(imp, cc) : offset;
		float[] colorValues = otherChannel ? readChannel(imp, cc, sx, sy, sz, tw, th, td, otherOffset) : raw;
		int[] displayColors = readDisplayColors(imp, sx, sy, sz, tw, th, td);
		ColorModel otherLut = null;
		double otherMin = 0;
		double otherMax = 255;
		if (otherChannel && imp instanceof CompositeImage) {
			LUT channelLut = ((CompositeImage) imp).getChannelLut(cc);
			otherLut = channelLut;
			otherMin = channelLut.min;
			otherMax = channelLut.max;
		} else if (otherChannel) {
			otherLut = imp.getProcessor().getColorModel();
			otherMin = imp.getDisplayRangeMin();
			otherMax = imp.getDisplayRangeMax();
		}
		Calibration cal = imp.getCalibration();
		double voxelDepth = 1;
		if (cal != null && cal.pixelWidth > 0 && cal.pixelDepth > 0) {
			voxelDepth = cal.pixelDepth / cal.pixelWidth;
		}
		ImageProcessor ip = imp.getProcessor();
		double iso;
		if (!(ip instanceof ColorProcessor) && ip.getMinThreshold() != ImageProcessor.NO_THRESHOLD) {
			iso = ip.getMinThreshold();
		} else {
			iso = (imp.getDisplayRangeMin() + imp.getDisplayRangeMax()) / 2.0;
		}
		synchronized (this) {
			meshOnly = false;
			meshFileColors = null;
			data = values;
			/* The smoothed values of the former data are no longer needed */
			smoothSource = null;
			smoothField = null;
			rawData = active.isAll() ? null : raw;
			activeSelection = active;
			nx = tw;
			ny = th;
			nz = td;
			stepX = sx;
			stepY = sy;
			stepZ = sz * voxelDepth;
			this.voxelDepth = voxelDepth;
			width = w;
			height = h;
			depth = (float) (d * voxelDepth);
			displayMin = imp.getDisplayRangeMin();
			displayMax = imp.getDisplayRangeMax();
			if (ip instanceof ColorProcessor) {
				displayMin = 0;
				displayMax = 255;
			}
			pixelSize = cal != null && cal.pixelWidth > 0 ? cal.pixelWidth : 1;
			unit = cal != null ? cal.getUnit() : "pixel";
			lut = ip instanceof ColorProcessor ? null : ip.getColorModel();
			fullData = null;
			fullKey = null;
			fullPrepareKey = null;
			fullSmoothField = null;
			/* A reload of the same stack keeps a selected iso value (and the removed parts of the surface)! */
			boolean keepIso = imp == image && isoExplicit;
			if (imp != image) {
				resetRemoved();
			}
			image = imp;
			if (!keepIso) {
				isoValue = iso;
			}
			isoExplicit = keepIso;
			valueOffset = offset;
			colorData = colorValues;
			colorOffset = otherOffset;
			customColorData = false;
			customColorRange = false;
			imageColors = displayColors;
			colorLut = otherChannel ? otherLut : lut;
			colorMin = otherChannel ? otherMin : displayMin;
			colorMax = otherChannel ? otherMax : displayMax;
		}
		update();
		return true;
	}

	/* The values of a channel (current frame) of a stack with a reduced resolution! */
	/**
	 * The gray value of an RGB pixel for the iso surface and the measurements (the
	 * luminance 0.299 R + 0.587 G + 0.114 B).
	 */
	static float luminance(int c) {
		return (float) (0.299 * ((c >> 16) & 0xff) + 0.587 * ((c >> 8) & 0xff) + 0.114 * (c & 0xff));
	}

	/*
	 * The offset of the values of a channel: the minimum of a 64-bit stack (the
	 * values are stored as value - offset in float, see readChannel), else 0!
	 */
	private static double stackOffset(ImagePlus imp, int channel) {
		ImageStack stack = imp.getStack();
		int d = imp.getNSlices(), frame = imp.getFrame();
		double min = Double.POSITIVE_INFINITY;
		for (int z = 0; z < d; z++) {
			ImageProcessor ip = stack.getProcessor(imp.getStackIndex(channel, z + 1, frame));
			if (!(ip instanceof ij.process.DoubleProcessor)) {
				return 0;
			}
			ij.process.DoubleProcessor dp = (ij.process.DoubleProcessor) ip;
			int n = ip.getWidth() * ip.getHeight();
			for (int i = 0; i < n; i++) {
				double v = dp.getd(i);
				if (v < min) {
					min = v;
				}
			}
		}
		return Double.isFinite(min) ? min : 0;
	}

	private static float[] readChannel(ImagePlus imp, int channel, int sx, int sy, int sz, int tw, int th,
			int td, double offset) {
		float[] values = new float[tw * th * td];
		ImageStack stack = imp.getStack();
		int d = imp.getNSlices();
		int frame = imp.getFrame();
		/* The planes in parallel (a virtual stack in their order: its reading may not be thread safe) */
		forPlanes(stack, td, tw * th, (z0, z1) -> {
			for (int z = z0; z < z1; z++) {
				ImageProcessor ip = stack.getProcessor(imp.getStackIndex(channel, Math.min(d, z * sz + 1), frame));
				boolean rgb = ip instanceof ColorProcessor;
				for (int y = 0; y < th; y++) {
					for (int x = 0; x < tw; x++) {
						float value;
						if (rgb) {
							int c = ip.getPixel(x * sx, y * sy);
							value = luminance(c);
						} else if (ip instanceof ij.process.DoubleProcessor) {
							/* 64-bit: the difference to the offset in double, then float */
							value = (float) (((ij.process.DoubleProcessor) ip).getd(x * sx, y * sy) - offset);
						} else {
							value = ip.getf(x * sx, y * sy);
						}
						values[(z * th + y) * tw + x] = Float.isNaN(value) ? 0 : value;
					}
				}
			}
		});
		return values;
	}

	/* Planes of a stack in parallel (see forRanges), those of a virtual stack in their order */
	private static void forPlanes(ImageStack stack, int planes, int perPlane, Range range) {
		if (stack.isVirtual()) {
			range.run(0, planes);
		} else {
			forRanges(planes, perPlane, range);
		}
	}

	/*
	 * The colors of the stack like displayed in ImageJ: the RGB colors, the merged
	 * colors of the active channels of a composite image (added like in ImageJ) or
	 * the LUT colors (display range) of the channel!
	 */
	private static int[] readDisplayColors(ImagePlus imp, int sx, int sy, int sz, int tw, int th, int td) {
		int[] colors = new int[tw * th * td];
		ImageStack stack = imp.getStack();
		int d = imp.getNSlices();
		int frame = imp.getFrame();
		CompositeImage ci = imp instanceof CompositeImage ? (CompositeImage) imp : null;
		boolean composite = ci != null && ci.getMode() == IJ.COMPOSITE;
		int channels = imp.getNChannels();
		boolean[] active = composite ? ci.getActiveChannels() : null;
		for (int c = 1; c <= channels; c++) {
			if (composite ? (active != null && c <= active.length && !active[c - 1]) : c != imp.getChannel()) {
				continue;
			}
			ColorModel cm;
			double min, max;
			if (ci != null) {
				LUT channelLut = ci.getChannelLut(c);
				cm = channelLut;
				min = channelLut.min;
				max = channelLut.max;
			} else {
				cm = imp.getProcessor().getColorModel();
				min = imp.getDisplayRangeMin();
				max = imp.getDisplayRangeMax();
			}
			double range = max > min ? max - min : 1;
			int[] table = new int[256];
			for (int i = 0; i < 256; i++) {
				table[i] = cm.getRGB(i) & 0xffffff;
			}
			final int ch = c;
			forPlanes(stack, td, tw * th, (z0, z1) -> {
				for (int z = z0; z < z1; z++) {
					ImageProcessor ip = stack.getProcessor(imp.getStackIndex(ch, Math.min(d, z * sz + 1), frame));
					boolean rgb = ip instanceof ColorProcessor;
					for (int y = 0; y < th; y++) {
						for (int x = 0; x < tw; x++) {
							int color;
							if (rgb) {
								color = ip.getPixel(x * sx, y * sy) & 0xffffff;
							} else {
								double v = (ip.getf(x * sx, y * sy) - min) / range * 255.0;
								int index = Double.isNaN(v) ? 0 : (int) Math.max(0, Math.min(255, Math.round(v)));
								color = table[index];
							}
							int i = (z * th + y) * tw + x;
							/* Added and clamped (composite)! */
							int old = colors[i];
							int red = Math.min(255, ((old >> 16) & 0xff) + ((color >> 16) & 0xff));
							int green = Math.min(255, ((old >> 8) & 0xff) + ((color >> 8) & 0xff));
							int blue = Math.min(255, (old & 0xff) + (color & 0xff));
							colors[i] = (red << 16) | (green << 8) | blue;
						}
					}
				}
			});
		}
		return colors;
	}

	/**
	 * Sets the data of the iso surface (e.g., of a dynamic model) and computes the
	 * surface in the background. The values are copied.
	 * 
	 * @param values the values (index = (z * height + y) * width + x)
	 * @param w      the width (x)
	 * @param h      the height (y)
	 * @param d      the depth (z)
	 */
	public void setData(float[] values, int w, int h, int d) {
		setData(values, w, h, d, 1.0);
	}

	/**
	 * Sets the data of the iso surface (e.g., of a dynamic model) and computes the
	 * surface in the background. The values are copied. The iso value is kept if
	 * it has been set (see setIsoValue), else the center of the value range is
	 * used.
	 * 
	 * @param values     the values (index = (z * height + y) * width + x)
	 * @param w          the width (x)
	 * @param h          the height (y)
	 * @param d          the depth (z)
	 * @param voxelDepth the depth of a voxel relative to its width
	 */
	public void setData(float[] values, int w, int h, int d, double voxelDepth) {
		if (values == null || w < 1 || h < 1 || d < 1 || values.length < w * h * d) {
			throw new IllegalArgumentException("The size of the data doesn't fit!");
		}
		float[] copy = Arrays.copyOf(values, w * h * d);
		float min = Float.MAX_VALUE;
		float max = -Float.MAX_VALUE;
		for (int i = 0; i < copy.length; i++) {
			if (Float.isNaN(copy[i])) {
				copy[i] = 0;
			}
			min = Math.min(min, copy[i]);
			max = Math.max(max, copy[i]);
		}
		synchronized (this) {
			meshOnly = false;
			meshFileColors = null;
			data = copy;
			smoothSource = null;
			smoothField = null;
			rawData = null;
			activeSelection = ValueSelection.ALL;
			resetRemoved();
			nx = w;
			ny = h;
			nz = d;
			stepX = 1;
			stepY = 1;
			stepZ = voxelDepth;
			this.voxelDepth = voxelDepth;
			width = w;
			height = h;
			depth = (float) (d * voxelDepth);
			displayMin = min;
			displayMax = max;
			pixelSize = 1;
			unit = "pixel";
			lut = null;
			image = null;
			if (!isoExplicit) {
				isoValue = (min + max) / 2.0;
			}
			imageColors = null;
			colorLut = null;
			/* A color array (see setColorData) of the same size is kept! */
			valueOffset = 0;
			if (!customColorData || colorData == null || colorData.length != copy.length) {
				customColorData = false;
				colorData = copy;
				colorOffset = 0;
				if (!customColorRange) {
					colorMin = min;
					colorMax = max;
				}
			}
		}
		update();
	}

	/**
	 * Sets an array for the colors of the surface (e.g., a heat map of another
	 * variable of a model). The array has the size and the layout of the data
	 * (see setData) and is kept for the following setData calls. The color mode is
	 * set to COLOR_INTENSITY (always, also after COLOR_DEPTH). The values are mapped to the colors of the color map
	 * (see setColorMap) with the color range (see setColorRange, default: the
	 * minimum and maximum of the array).
	 * 
	 * @param values the values (index = (z * height + y) * width + x)
	 */
	public void setColorData(float[] values) {
		float[] copy = values.clone();
		float min = Float.MAX_VALUE;
		float max = -Float.MAX_VALUE;
		for (int i = 0; i < copy.length; i++) {
			if (Float.isNaN(copy[i])) {
				copy[i] = 0;
			}
			min = Math.min(min, copy[i]);
			max = Math.max(max, copy[i]);
		}
		synchronized (this) {
			colorData = copy;
			colorOffset = 0;
			customColorData = true;
			if (!customColorRange) {
				colorMin = min;
				colorMax = max;
			}
			colorMode = COLOR_INTENSITY;
			colorsDirty = true;
		}
	}

	/**
	 * Sets an array for the colors of the surface (values[x][y][z], see
	 * setColorData(float[])).
	 */
	public void setColorData(double[][][] values) {
		setColorData(flatten(values));
	}

	/**
	 * Sets an array for the colors of the surface (values[x][y][z], see
	 * setColorData(float[])).
	 */
	public void setColorData(float[][][] values) {
		int w = values.length, h = values[0].length, d = values[0][0].length;
		float[] f = new float[w * h * d];
		for (int x = 0; x < w; x++) {
			for (int y = 0; y < h; y++) {
				for (int z = 0; z < d; z++) {
					f[(z * h + y) * w + x] = values[x][y][z];
				}
			}
		}
		setColorData(f);
	}

	private static float[] flatten(double[][][] values) {
		int w = values.length, h = values[0].length, d = values[0][0].length;
		float[] f = new float[w * h * d];
		for (int x = 0; x < w; x++) {
			for (int y = 0; y < h; y++) {
				for (int z = 0; z < d; z++) {
					f[(z * h + y) * w + x] = (float) values[x][y][z];
				}
			}
		}
		return f;
	}

	/**
	 * Resets the color settings to the defaults: no color array (see
	 * setColorData), the value range of the data, the default color map (the LUT
	 * of the image or Viridis), no transfer function and the sample depth 1. The color mode is not
	 * changed. Useful at the start of a model, because the iso surface keeps the
	 * settings of a former model.
	 */
	public synchronized void resetColors() {
		customColorData = false;
		colorData = data;
		colorOffset = valueOffset;
		customColorRange = false;
		colorMin = displayMin;
		colorMax = displayMax;
		customColorTable = null;
		colorSampleDepth = 1;
		transferFunction = null;
		opacityMapping = false;
		colorsDirty = true;
	}

	/**
	 * Removes the color array (see setColorData). The colors are computed from the
	 * data again.
	 */
	public synchronized void clearColorData() {
		customColorData = false;
		colorData = data;
		colorOffset = valueOffset;
		if (!customColorRange) {
			colorMin = displayMin;
			colorMax = displayMax;
		}
		colorsDirty = true;
	}

	/**
	 * Sets the value range of the colors (the first and the last color of the
	 * color map).
	 * 
	 * @param min the value of the first color
	 * @param max the value of the last color
	 */
	public synchronized void setColorRange(double min, double max) {
		colorMin = min;
		colorMax = max;
		customColorRange = true;
		colorsDirty = true;
	}

	/**
	 * Uses the minimum and the maximum of the color values as the color range
	 * again.
	 */
	public synchronized void resetColorRange() {
		customColorRange = false;
		if (colorData != null) {
			float min = Float.MAX_VALUE;
			float max = -Float.MAX_VALUE;
			for (float v : colorData) {
				min = Math.min(min, v);
				max = Math.max(max, v);
			}
			colorMin = min + colorOffset;
			colorMax = max + colorOffset;
		}
		colorsDirty = true;
	}

	/**
	 * Sets the color map of the colors by the name of an ImageJ LUT (e.g.,
	 * "Fire", "Spectrum", "Ice", "16 colors", any entry of the Lookup Tables menu)
	 * or "Viridis". null uses the default (the LUT of the image or Viridis).
	 * 
	 * @param name the name of the LUT
	 * @return true if the LUT has been found
	 */
	public boolean setColorMap(String name) {
		if (name == null) {
			setColorMap((ColorModel) null);
			return true;
		}
		if (name.equalsIgnoreCase("viridis")) {
			synchronized (this) {
				customColorTable = colorTable(null, true);
				colorsDirty = true;
			}
			return true;
		}
		ColorModel cm = LutLoader.getLut(name);
		if (cm == null) {
			return false;
		}
		setColorMap(cm);
		return true;
	}

	/**
	 * Sets the color map of the colors (e.g., an ImageJ LUT). null uses the
	 * default (the LUT of the image or Viridis).
	 * 
	 * @param cm the color model (256 colors)
	 */
	public synchronized void setColorMap(ColorModel cm) {
		customColorTable = cm != null ? colorTable(cm, false) : null;
		colorsDirty = true;
	}

	/**
	 * The distance (voxels) inside of the surface where the color values are
	 * sampled (default 1, 0 = at the surface).
	 * 
	 * @param voxels the distance in voxels
	 */
	public synchronized void setColorSampleDepth(float voxels) {
		colorSampleDepth = Math.max(0, voxels);
		colorsDirty = true;
	}

	/**
	 * Sets the data of the iso surface (e.g., of a dynamic model) and computes the
	 * surface in the background.
	 * 
	 * @param values the values (values[x][y][z])
	 */
	public void setData(double[][][] values) {
		int w = values.length;
		int h = values[0].length;
		int d = values[0][0].length;
		float[] f = new float[w * h * d];
		for (int x = 0; x < w; x++) {
			for (int y = 0; y < h; y++) {
				for (int z = 0; z < d; z++) {
					f[(z * h + y) * w + x] = (float) values[x][y][z];
				}
			}
		}
		setData(f, w, h, d);
	}

	/**
	 * Sets the data of the iso surface (e.g., of a dynamic model) and computes the
	 * surface in the background.
	 * 
	 * @param values the values (values[x][y][z])
	 */
	public void setData(float[][][] values) {
		int w = values.length;
		int h = values[0].length;
		int d = values[0][0].length;
		float[] f = new float[w * h * d];
		for (int x = 0; x < w; x++) {
			for (int y = 0; y < h; y++) {
				for (int z = 0; z < d; z++) {
					f[(z * h + y) * w + x] = values[x][y][z];
				}
			}
		}
		setData(f, w, h, d);
	}

	/**
	 * Computes the iso surface in the calling thread (e.g., in a time step of a
	 * model, so that the surface fits to the data of the step). The surface is
	 * displayed with the next frame.
	 */
	public void computeNow() {
		float[] values;
		int w, h, d;
		double iso;
		float sigma;
		int iterations;
		synchronized (this) {
			if (data == null) {
				return;
			}
			values = data;
			w = nx;
			h = ny;
			d = nz;
			iso = meshIso();
			/* The smoothing in voxels of the stack (the reduced display: in its voxels) */
			sigma = smoothing / stepX;
			iterations = meshSmoothing;
		}
		Cut cut = currentCut();
		Mesh mesh = meshOf(smoothed(values, w, h, d, sigma), w, h, d, iso, iterations, cut);
		setMesh(values, mesh, cut);
	}

	/*
	 * The smoothed values of the displayed surface (cached: the same values with the
	 * same smoothing aren't smoothed again, e.g. after a change of the iso value)
	 */
	private float[] smoothed(float[] values, int w, int h, int d, float sigma) {
		if (sigma <= 0) {
			return values;
		}
		synchronized (this) {
			float[] cached = smoothField != null && smoothSource == values && smoothSigma == sigma ? smoothField.get() : null;
			if (cached != null) {
				return cached;
			}
			/* The former field is no longer needed */
			smoothSource = null;
			smoothField = null;
		}
		float[] field = gaussian(values, w, h, d, sigma);
		synchronized (this) {
			if (values == data) {
				smoothSource = values;
				smoothSigma = sigma;
				smoothField = new java.lang.ref.SoftReference<>(field);
			}
		}
		return field;
	}

	/**
	 * Loads the last loaded stack again (e.g., after a change of the maximum
	 * size).
	 */
	public boolean reload() {
		return image != null && load(image);
	}

	/**
	 * Returns the surface for the measurements (see Measurement3d): the displayed
	 * surface or, if the display is reduced, the surface of the stack in the full
	 * resolution with the same iso value, smoothing (in voxels of the stack), mesh
	 * smoothing and cut (computed and cached until a change). So the measured
	 * surface is the displayed surface in the full resolution and the reduction of
	 * the display doesn't change the measurements.
	 */
	MeasureData getMeasurementData() {
		MeasureData display = getMeasureData();
		int resolution;
		synchronized (this) {
			resolution = meshOnly ? 1 : measureResolution;
		}
		if (display == null || (!isReduced() && resolution == 1)) {
			return display;
		}
		ImagePlus imp;
		double iso;
		float sigma;
		int iterations;
		double voxelDepth;
		ValueSelection active;
		synchronized (this) {
			imp = image;
			iso = isoValue;
			active = activeSelection;
			/* The smoothing in voxels of the stack */
			sigma = smoothing;
			iterations = meshSmoothing;
			voxelDepth = this.voxelDepth;
		}
		if (imp == null) {
			return display;
		}
		int w = imp.getWidth(), h = imp.getHeight(), d = imp.getNSlices();
		/* The resolution which fits into the memory (the upsampled stack) */
		while (resolution > 1 && (long) w * h * d * resolution * resolution * resolution > MAX_MEASURE_VOXELS) {
			resolution--;
		}
		int f = resolution;
		Cut cut = currentCut(1f / f, 1f / f, (float) (voxelDepth / f));
		List<Object> key = new ArrayList<>(List.of(imp, imp.getChannel(), imp.getFrame(), iso, sigma, iterations, f, active));
		key.addAll(cut.key);
		synchronized (this) {
			if (fullData != null && key.equals(fullKey)) {
				/* The removed parts of the surface (changed without a new mesh) */
				if (fullData.hiddenVersion != removedVersion) {
					fullData.hidden = hidden(fullData.vertices, fullData.triangles, fullData.nx, fullData.ny, fullData.nz);
					fullData.hiddenVersion = removedVersion;
				}
				return fullData;
			}
		}
		double offset;
		/*
		 * The values (read, upsampled) and the smoothed values of the last measured
		 * surface are used again if only the iso value, the mesh smoothing or the cut
		 * has been changed
		 */
		List<Object> prepareKey = new ArrayList<>(List.of(imp, imp.getChannel(), imp.getFrame(), sigma, f, active));
		float[] raw = null, values = null, field = null;
		synchronized (this) {
			offset = valueOffset;
			if (fullData != null && prepareKey.equals(fullPrepareKey)) {
				values = fullData.data;
				raw = fullData.values;
				field = fullSmoothField != null ? fullSmoothField.get() : null;
			} else {
				/* The former values are no longer needed */
				fullSmoothField = null;
			}
		}
		if (values == null) {
			raw = readChannel(imp, imp.getChannel(), 1, 1, 1, w, h, d, offset);
			/* A selection (e.g., labels): the field of the selection, upsampled like the values */
			values = active.isAll() ? raw : active.field(raw, offset);
			if (f > 1) {
				values = upsample(values, w, h, d, f);
				raw = active.isAll() ? values : upsample(raw, w, h, d, f);
			}
		}
		/* The smoothing in voxels of the stack: in voxels of the upsampled stack */
		if (field == null) {
			field = sigma > 0 ? gaussian(values, w * f, h * f, d * f, sigma * f) : values;
		}
		double level = active.isAll() ? iso - offset : active.isoLevel();
		Mesh mesh = meshOf(field, w * f, h * f, d * f, level, iterations, cut);
		MeasureData m = new MeasureData();
		m.vertices = mesh.vertices;
		m.triangles = mesh.triangles;
		m.data = values;
		m.values = raw;
		m.valuesOffset = offset;
		m.selection = active;
		m.nx = w * f;
		m.ny = h * f;
		m.nz = d * f;
		m.stepX = 1.0 / f;
		m.stepY = 1.0 / f;
		m.stepZ = voxelDepth / f;
		m.resolution = f;
		/* With a selection the data is the field of the selection (its iso value) */
		m.valueOffset = active.isAll() ? offset : 0;
		m.pixelSize = display.pixelSize;
		m.unit = display.unit;
		m.isoValue = active.isAll() ? iso : active.isoLevel();
		m.image = imp;
		synchronized (this) {
			if (image == imp) {
				m.hidden = hidden(m.vertices, m.triangles, m.nx, m.ny, m.nz);
				m.hiddenVersion = removedVersion;
				fullData = m;
				fullKey = key;
				fullPrepareKey = prepareKey;
				/* The smoothed values (without smoothing: the values of fullData) */
				fullSmoothField = field != values ? new java.lang.ref.SoftReference<>(field) : null;
			}
		}
		return m;
	}

	/**
	 * Sets the resolution of the measured surface: 1 measures the iso surface of
	 * the voxels of the stack (the default), 2 - 4 the iso surface of the stack
	 * upsampled with cubic interpolation (Catmull-Rom) by this factor in x, y and z
	 * (more accurate for small objects of a few voxels, the display is not
	 * changed). The factor is reduced if the upsampled stack would be too large.
	 *
	 * @param resolution the factor (1 - 4)
	 */
	public void setMeasureResolution(int resolution) {
		synchronized (this) {
			int r = Math.max(1, Math.min(4, resolution));
			if (r != measureResolution) {
				measureResolution = r;
				fullData = null;
				fullKey = null;
				fullPrepareKey = null;
				fullSmoothField = null;
			}
		}
	}

	/** Returns the resolution of the measured surface (see setMeasureResolution). */
	public synchronized int getMeasureResolution() {
		return measureResolution;
	}

	/*
	 * The stack upsampled by the factor with cubic convolution (Catmull-Rom,
	 * separable, interpolating: the values of the voxels are kept; clamped at the
	 * borders). The voxel j of the upsampled stack is at the position (j + 0.5) / f
	 * - 0.5 of the stack (the same extent). The cubic interpolation reconstructs
	 * curved surfaces better than the trilinear interpolation (small objects)!
	 */
	private static float[] upsample(float[] values, int w, int h, int d, int f) {
		float[] a = values;
		int[] size = { w, h, d };
		for (int axis = 0; axis < 3; axis++) {
			int n = size[axis], m = n * f;
			/* The four source indices and weights of the positions of the axis */
			int[][] index = new int[m][4];
			double[][] weight = new double[m][4];
			for (int j = 0; j < m; j++) {
				double g = (j + 0.5) / f - 0.5;
				int i0 = (int) Math.floor(g);
				double t = g - i0;
				weight[j][0] = ((-0.5 * t + 1.0) * t - 0.5) * t;
				weight[j][1] = (1.5 * t - 2.5) * t * t + 1.0;
				weight[j][2] = ((-1.5 * t + 2.0) * t + 0.5) * t;
				weight[j][3] = (0.5 * t - 0.5) * t * t;
				for (int k = 0; k < 4; k++) {
					index[j][k] = Math.max(0, Math.min(n - 1, i0 - 1 + k));
				}
			}
			int sx = axis == 0 ? m : size[0], sy = axis == 1 ? m : size[1], sz = axis == 2 ? m : size[2];
			float[] b = new float[sx * sy * sz];
			int ow = size[0], oh = size[1];
			int ax = axis;
			float[] src0 = a;
			/* The planes in parallel (each value from the values before) */
			forRanges(sz, sx * sy, (z0, z1) -> {
				for (int z = z0; z < z1; z++) {
					for (int y = 0; y < sy; y++) {
						for (int x = 0; x < sx; x++) {
							int j = ax == 0 ? x : ax == 1 ? y : z;
							double v = 0;
							for (int k = 0; k < 4; k++) {
								int i = index[j][k];
								int src = ax == 0 ? (z * oh + y) * ow + i : ax == 1 ? (z * oh + i) * ow + x : (i * oh + y) * ow + x;
								v += weight[j][k] * src0[src];
							}
							b[(z * sy + y) * sx + x] = (float) v;
						}
					}
				}
			});
			size[axis] = m;
			a = b;
		}
		return a;
	}

	/** Returns true if the display is reduced to the maximum size (see setMaxSize). */
	public synchronized boolean isReduceDisplay() {
		return reduceDisplay;
	}

	/**
	 * Reduces the displayed surface of large stacks to the maximum size (faster,
	 * see setMaxSize). The measurements always use the full resolution. Applied
	 * when the stack is loaded (default: false, the full resolution).
	 */
	public synchronized void setReduceDisplay(boolean reduce) {
		reduceDisplay = reduce;
	}

	/**
	 * Returns true if the displayed surface of the loaded stack has been reduced
	 * (see setReduceDisplay and setMaxSize). The measurements use the full
	 * resolution.
	 */
	public synchronized boolean isReduced() {
		return image != null && data != null
				&& (nx < image.getWidth() || ny < image.getHeight() || nz < image.getNSlices());
	}

	/** Returns a description of the reduction ("512 x 512 x 320 -> 256 x 256 x 160") or null. */
	public synchronized String getReduction() {
		if (!isReduced()) {
			return null;
		}
		return image.getWidth() + " x " + image.getHeight() + " x " + image.getNSlices() + " -> " + nx + " x " + ny
				+ " x " + nz;
	}

	/**
	 * Removes the iso surface.
	 */
	public synchronized void clear() {
		meshOnly = false;
		meshFileColors = null;
		fullData = null;
		fullKey = null;
		fullPrepareKey = null;
		fullSmoothField = null;
		smoothSource = null;
		smoothField = null;
		data = null;
		rawData = null;
		activeSelection = ValueSelection.ALL;
		resetRemoved();
		image = null;
		meshVertices = null;
		meshTriangles = null;
		positions = null;
		normals = null;
		indices = null;
		colorData = null;
		imageColors = null;
		vertexColors = null;
		upload = true;
		notifyListener();
	}

	/**
	 * Computes the iso surface again in the background (e.g., after a change of
	 * the iso value or the smoothing).
	 */
	public synchronized void update() {
		if (data == null) {
			return;
		}
		dirty = true;
		if (worker == null || !worker.isAlive()) {
			worker = new Thread(this::computeLoop, "Bio7 Iso Surface");
			worker.setDaemon(true);
			worker.start();
		}
	}

	/** Returns true while the surface is computed in the background (see update). */
	public synchronized boolean isComputing() {
		return dirty || (worker != null && worker.isAlive());
	}

	/**
	 * Waits until the surface has been computed in the background, e.g., in a script
	 * after load or setIsoValue.
	 *
	 * @param timeoutMillis the maximum time to wait
	 * @return true if the surface is computed, false after the timeout
	 * @throws InterruptedException if the thread is interrupted
	 */
	public boolean waitForSurface(long timeoutMillis) throws InterruptedException {
		long end = System.currentTimeMillis() + timeoutMillis;
		while (isComputing()) {
			if (System.currentTimeMillis() > end) {
				return false;
			}
			Thread.sleep(10);
		}
		return true;
	}

	private void computeLoop() {
		while (true) {
			float[] values;
			int w, h, d;
			double iso;
			float sigma;
			int iterations;
			synchronized (this) {
				if (!dirty || data == null) {
					return;
				}
				dirty = false;
				values = data;
				w = nx;
				h = ny;
				d = nz;
				iso = meshIso();
				/* The smoothing in voxels of the stack (the reduced display: in its voxels) */
				sigma = smoothing / stepX;
				iterations = meshSmoothing;
			}
			Cut cut = currentCut();
			Mesh mesh = meshOf(smoothed(values, w, h, d, sigma), w, h, d, iso, iterations, cut);
			setMesh(values, mesh, cut);
		}
	}

	/* The cut of the mesh: planes in voxel coordinates and the mask of the removed voxels! */
	static class Cut {
		/* a, b, c, d: kept are the voxels with a x + b y + c z + d >= 0 (distance in voxels) */
		final List<float[]> planes = new ArrayList<>();
		Clipping.Mask mask;
		/* The state (for the comparison with a later state) */
		final List<Object> key = new ArrayList<>();

		boolean isEmpty() {
			return planes.isEmpty() && mask == null;
		}
	}

	/*
	 * The current cut of the clipping (the planes of the box and the cutting plane
	 * if the mesh is cut, see Clipping.setCutMesh, and the mask)!
	 */
	private Cut currentCut() {
		float sx, sy, sz;
		synchronized (this) {
			sx = stepX;
			sy = stepY;
			sz = (float) stepZ;
		}
		return currentCut(sx, sy, sz);
	}

	/*
	 * The cut for voxels of the size sx, sy, sz (pixels of the image), e.g. of a
	 * level of a pyramid (see PyramidMeasure)
	 */
	Cut cutFor(double sx, double sy, double sz) {
		return currentCut((float) sx, (float) sy, (float) sz);
	}

	/* The cut for voxels of the size sx, sy, sz (pixels, without the z scale)! */
	private Cut currentCut(float sx, float sy, float sz) {
		Clipping clip;
		boolean flip = HeightMaps.isFlipVertically();
		float w, h, scaledDepth;
		synchronized (this) {
			clip = clipping;
			w = width;
			sz = sz * zScale;
			h = height;
			scaledDepth = depth * zScale;
		}
		Cut cut = new Cut();
		if (clip == null) {
			return cut;
		}
		cut.mask = clip.getMask();
		cut.key.add(cut.mask);
		if (clip.isCutMesh()) {
			/* The scene coordinates (octant) of a voxel: (x + 0.5) * sx, flip ? (y + 0.5) * sy : h - (y + 0.5) * sy, (z + 0.5) * sz */
			double[] bounds = { 0, w, 0, h, 0, scaledDepth };
			for (double[] p : clip.getPlanes(bounds)) {
				double b = flip ? p[1] * sy : -p[1] * sy;
				double c0 = p[0] * 0.5 * sx + (flip ? p[1] * 0.5 * sy : p[1] * (h - 0.5 * sy)) + p[2] * 0.5 * sz + p[3];
				/* The distance in voxels (of the width) */
				cut.planes.add(new float[] { (float) (p[0]), (float) (b / sx), (float) (p[2] * sz / sx), (float) (c0 / sx) });
				for (double v : p) {
					cut.key.add(v);
				}
			}
			cut.key.add(flip);
		}
		return cut;
	}

	/**
	 * Sets the clipping for the cut of the mesh (see Clipping.setCutMesh and the
	 * mask). The surface is computed again after a change of the cut.
	 * 
	 * @param clipping the clipping or null
	 */
	public void setClipping(Clipping clipping) {
		synchronized (this) {
			this.clipping = clipping;
		}
		if (clipping != null) {
			clipping.addChangeListener(this::clippingChanged);
		}
		clippingChanged();
	}

	/* Computes the surface again if the cut has been changed! */
	private void clippingChanged() {
		Cut cut = currentCut();
		synchronized (this) {
			Object previous = computedClip;
			if (previous == null ? cut.isEmpty() : previous.equals(cut.key)) {
				return;
			}
		}
		update();
	}

	/* The mesh of smoothed values (see smoothed): the cut, Surface Nets and the mesh smoothing */
	private static Mesh meshOf(float[] smoothed, int w, int h, int d, double iso, int iterations, Cut cut) {
		if (cut != null && !cut.isEmpty()) {
			smoothed = cutField(smoothed, w, h, d, (float) iso, cut);
		}
		Mesh mesh = surfaceNets(smoothed, w, h, d, (float) iso);
		taubinSmoothing(mesh, iterations);
		return mesh;
	}

	/*
	 * The intersection of the inside of the surface with the kept half spaces and
	 * the kept voxels of the mask (the minimum of the signed distances), so the cut
	 * surface is closed with caps (CSG)!
	 */
	private static float[] cutField(float[] f, int w, int h, int d, float iso, Cut cut) {
		float[] range = minMax(f);
		float min = range[0], max = range[1];
		/* The slope of the distance fields (value change per voxel) */
		float slope = Math.max(Math.max(max - iso, iso - min) / 2, 1e-6f);
		float[] maskField = null;
		if (cut.mask != null) {
			/* +1 kept, -1 removed, smoothed (the boundary at 0) */
			float[] m = new float[w * h * d];
			forRanges(d, w * h, (z0, z1) -> {
				for (int z = z0; z < z1; z++) {
					int i = z * w * h;
					for (int y = 0; y < h; y++) {
						for (int x = 0; x < w; x++) {
							m[i++] = cut.mask.isRemoved((x + 0.5) / w, (y + 0.5) / h, (z + 0.5) / d) ? -1 : 1;
						}
					}
				}
			});
			maskField = gaussian(m, w, h, d, 0.7f);
		}
		float[] g = new float[f.length];
		float[] mf = maskField;
		forRanges(d, w * h, (z0, z1) -> {
			for (int z = z0; z < z1; z++) {
				int i = z * w * h;
				for (int y = 0; y < h; y++) {
					for (int x = 0; x < w; x++) {
						float v = f[i] - iso;
						for (float[] p : cut.planes) {
							v = Math.min(v, (p[0] * x + p[1] * y + p[2] * z + p[3]) * slope);
						}
						/*
						 * Only near the boundary of the mask: the kept voxels far from it (+1) don't
						 * limit the values (else the surfaces of all objects would move)
						 */
						if (mf != null && mf[i] < 0.9999f) {
							v = Math.min(v, mf[i] * slope);
						}
						g[i++] = v + iso;
					}
				}
			}
		});
		return g;
	}

	/* Sets a computed mesh (if the data hasn't been changed in the meantime)! */
	private void setMesh(float[] values, Mesh mesh, Cut cut) {
		synchronized (this) {
			if (values != data) {
				return; // new data has been set
			}
			computedClip = cut.isEmpty() ? null : cut.key;
			meshVertices = mesh.vertices;
			meshTriangles = mesh.triangles;
			bake(HeightMaps.isFlipVertically());
			colorsDirty = true;
			upload = true;
		}
		notifyListener();
	}

	/*
	 * The vertex colors (RGB) of the color mode: the intensity of the color data
	 * one voxel inside of the surface or the depth (z), mapped with the LUT!
	 */
	private void ensureColors() {
		if (!colorsDirty) {
			return;
		}
		colorsDirty = false;
		vertexColors = null;
		vertexAlpha = null;
		vertexIndices = null;
		if (objectColors != null) {
			/* The colors of the measured objects (removed with a new mesh) */
			if (objectColorsMesh == meshTriangles && meshVertices != null
					&& objectColors.length == meshVertices.length) {
				vertexColors = objectColors;
				return;
			}
			objectColors = null;
			objectColorsMesh = null;
		}
		if (meshOnly) {
			/* An imported mesh: the colors of the file */
			if (colorMode != COLOR_SINGLE && meshFileColors != null && meshVertices != null
					&& meshFileColors.length == meshVertices.length) {
				vertexColors = meshFileColors;
			}
			return;
		}
		if (colorMode == COLOR_SINGLE || meshVertices == null || colorData == null
				|| colorData.length != nx * ny * nz) {
			return;
		}
		int n = meshVertices.length / 3;
		float[] colors = new float[n * 3];
		if (colorMode == COLOR_IMAGE && imageColors != null && !customColorData) {
			/* The displayed colors one voxel inside of the surface (the normals point outside)! */
			float[] inside = computeNormals(meshVertices, meshTriangles);
			for (int i = 0; i < n; i++) {
				sampleColor(imageColors, nx, ny, nz, meshVertices[i * 3] - inside[i * 3],
						meshVertices[i * 3 + 1] - inside[i * 3 + 1], meshVertices[i * 3 + 2] - inside[i * 3 + 2], colors,
						i * 3);
			}
			vertexColors = colors;
			return;
		}
		int[] table;
		float[] inward = null;
		/* Without displayed colors (data of a model): the intensity! */
		if (colorMode == COLOR_INTENSITY || colorMode == COLOR_IMAGE) {
			table = customColorTable != null ? customColorTable : colorTable(colorLut, false);
			inward = computeNormals(meshVertices, meshTriangles);
		} else {
			table = customColorTable != null ? customColorTable : colorTable(lut, true);
		}
		/* The transfer function: colors and (optional) opacities! */
		float[] alphaTable = null;
		float[] alphas = null;
		if (transferFunction != null) {
			table = transferFunction.getColorTable();
			if (opacityMapping) {
				alphaTable = transferFunction.getOpacityTable();
				alphas = new float[n];
			}
		}
		float depthInside = colorSampleDepth;
		int[] indices = new int[n];
		double range = colorMax > colorMin ? colorMax - colorMin : 1;
		for (int i = 0; i < n; i++) {
			float x = meshVertices[i * 3];
			float y = meshVertices[i * 3 + 1];
			float z = meshVertices[i * 3 + 2];
			double t;
			if (inward != null) {
				/* The normals point outside (lower values)! */
				float value = sample(colorData, nx, ny, nz, x - depthInside * inward[i * 3],
						y - depthInside * inward[i * 3 + 1], z - depthInside * inward[i * 3 + 2]);
				t = (value + colorOffset - colorMin) / range;
			} else {
				t = nz > 1 ? z / (nz - 1) : 0;
			}
			int index = (int) Math.max(0, Math.min(255, Math.round(t * 255)));
			int rgb = table[index];
			colors[i * 3] = ((rgb >> 16) & 0xff) / 255f;
			colors[i * 3 + 1] = ((rgb >> 8) & 0xff) / 255f;
			colors[i * 3 + 2] = (rgb & 0xff) / 255f;
			if (alphas != null) {
				alphas[i] = alphaTable[index];
			}
			indices[i] = index;
		}
		vertexColors = colors;
		vertexAlpha = alphas;
		vertexIndices = indices;
	}

	/**
	 * Sets a transfer function for the colors (and with the opacity mapping for
	 * the opacities) of the surface. The color values (see the color mode and
	 * setColorData) are mapped with the color range (see setColorRange) to the
	 * positions 0 - 1 of the function. The color mode COLOR_SINGLE is changed to
	 * COLOR_INTENSITY. null removes the transfer function.
	 * 
	 * @param tf the transfer function (copied) or null
	 */
	public synchronized void setTransferFunction(TransferFunction tf) {
		transferFunction = tf != null ? tf.copy() : null;
		if (transferFunction != null && colorMode == COLOR_SINGLE) {
			colorMode = COLOR_INTENSITY;
		}
		colorsDirty = true;
	}

	public synchronized TransferFunction getTransferFunction() {
		return transferFunction != null ? transferFunction.copy() : null;
	}

	/**
	 * Uses the opacities of the transfer function for the vertices (like the
	 * opacity mapping of ParaView). The surface becomes transparent where the
	 * opacity of the function is low.
	 */
	public synchronized void setOpacityMapping(boolean mapping) {
		opacityMapping = mapping;
		colorsDirty = true;
	}

	/** The data value of the first color (the position 0 of the transfer function). */
	public synchronized double getColorMin() {
		return colorMin;
	}

	/** The data value of the last color (the position 1 of the transfer function). */
	public synchronized double getColorMax() {
		return colorMax;
	}

	public synchronized boolean isOpacityMapping() {
		return opacityMapping;
	}

	/**
	 * Returns the histogram (256 bins) of the color values of the surface
	 * vertices (the values which are mapped with the transfer function) or, if no
	 * vertex colors are available, of all color values.
	 */
	public synchronized int[] getSurfaceHistogram() {
		if (colorsDirty) {
			ensureColors();
			// The new colors must be uploaded with the next rendering
			upload = true;
		}
		if (vertexIndices == null) {
			return getHistogram();
		}
		int[] histogram = new int[256];
		for (int index : vertexIndices) {
			histogram[index]++;
		}
		return histogram;
	}

	/**
	 * Returns the position (0 - 1) of the iso value in the color range (the color
	 * values of the same channel at the surface are close to it) or NaN.
	 */
	public synchronized double getIsoPosition() {
		if (colorMode != COLOR_INTENSITY || customColorData || colorMax <= colorMin || !activeSelection.isAll()) {
			return Double.NaN;
		}
		return Math.max(0, Math.min(1, (isoValue - colorMin) / (colorMax - colorMin)));
	}

	/**
	 * Returns the histogram (256 bins) of the color values in the color range
	 * (for the transfer function editor) or null.
	 */
	public synchronized int[] getHistogram() {
		if (colorData == null) {
			return null;
		}
		double range = colorMax > colorMin ? colorMax - colorMin : 1;
		int[] histogram = new int[256];
		for (float v : colorData) {
			int index = (int) Math.round((v + colorOffset - colorMin) / range * 255);
			if (index >= 0 && index <= 255) {
				histogram[index]++;
			}
		}
		return histogram;
	}

	/** Returns the LUT of the loaded stack (for the colors of a transfer function) or null. */
	public synchronized ColorModel getColorModel() {
		return colorLut != null ? colorLut : lut;
	}

	/* The colors of a LUT (or Viridis if no LUT or, optional, a gray LUT is available)! */
	private static int[] colorTable(ColorModel cm, boolean replaceGray) {
		int[] table = new int[256];
		boolean gray = true;
		if (cm != null) {
			for (int i = 0; i < 256; i++) {
				table[i] = cm.getRGB(i) & 0xffffff;
				int r = (table[i] >> 16) & 0xff, g = (table[i] >> 8) & 0xff, b = table[i] & 0xff;
				gray &= r == g && g == b;
			}
		}
		if (cm == null || (gray && replaceGray)) {
			for (int i = 0; i < 256; i++) {
				double f = i / 255.0 * (VIRIDIS.length - 1);
				int k = Math.min(VIRIDIS.length - 2, (int) f);
				double t = f - k;
				int c = 0;
				for (int shift = 16; shift >= 0; shift -= 8) {
					int a = (VIRIDIS[k] >> shift) & 0xff;
					int b = (VIRIDIS[k + 1] >> shift) & 0xff;
					c |= ((int) Math.round(a + t * (b - a))) << shift;
				}
				table[i] = c;
			}
		}
		return table;
	}

	/*
	 * The viewer in the coordinates of the positions (the current modelview
	 * matrix): {x, y, z, 1} the eye (perspective) or {dx, dy, dz, 0} the view
	 * direction (orthographic)
	 */
	private static double[] viewer(GL2 gl) {
		double[] m = new double[16], p = new double[16];
		gl.glGetDoublev(GL2.GL_MODELVIEW_MATRIX, m, 0);
		gl.glGetDoublev(GL2.GL_PROJECTION_MATRIX, p, 0);
		/* The inverse of the 3x3 part (column major) */
		double a = m[0], b = m[4], c = m[8], d = m[1], e = m[5], f = m[9], g = m[2], h = m[6], k = m[10];
		double det = a * (e * k - f * h) - b * (d * k - f * g) + c * (d * h - e * g);
		if (Math.abs(det) < 1e-300) {
			return null;
		}
		double[][] inv = { { (e * k - f * h) / det, (c * h - b * k) / det, (b * f - c * e) / det },
				{ (f * g - d * k) / det, (a * k - c * g) / det, (c * d - a * f) / det },
				{ (d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det } };
		boolean orthographic = Math.abs(p[11]) < 1e-12 && Math.abs(p[15] - 1) < 1e-12;
		if (orthographic) {
			/* The view direction (0, 0, -1) of the eye */
			return new double[] { -inv[0][2], -inv[1][2], -inv[2][2], 0 };
		}
		double tx = m[12], ty = m[13], tz = m[14];
		return new double[] { -(inv[0][0] * tx + inv[0][1] * ty + inv[0][2] * tz), -(inv[1][0] * tx + inv[1][1] * ty + inv[1][2] * tz),
				-(inv[2][0] * tx + inv[2][1] * ty + inv[2][2] * tz), 1 };
	}

	/* True if the triangle is seen from its inner side (the normal of the triangle points away from the viewer) */
	private boolean seenFromInside(int t, double[] viewer) {
		int a = indices[t * 3] * 3, b = indices[t * 3 + 1] * 3, c = indices[t * 3 + 2] * 3;
		double ux = positions[b] - positions[a], uy = positions[b + 1] - positions[a + 1], uz = positions[b + 2] - positions[a + 2];
		double wx = positions[c] - positions[a], wy = positions[c + 1] - positions[a + 1], wz = positions[c + 2] - positions[a + 2];
		double nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
		if (viewer[3] == 0) {
			/* Orthographic: the normal in the view direction */
			return nx * viewer[0] + ny * viewer[1] + nz * viewer[2] > 0;
		}
		return nx * (viewer[0] - positions[a]) + ny * (viewer[1] - positions[a + 1]) + nz * (viewer[2] - positions[a + 2]) < 0;
	}

	/* Trilinear interpolation of RGB colors (clamped at the borders)! */
	private static void sampleColor(int[] c, int w, int h, int d, float x, float y, float z, float[] out,
			int offset) {
		x = Math.max(0, Math.min(w - 1, x));
		y = Math.max(0, Math.min(h - 1, y));
		z = Math.max(0, Math.min(d - 1, z));
		int x0 = (int) x, y0 = (int) y, z0 = (int) z;
		int x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1), z1 = Math.min(d - 1, z0 + 1);
		float tx = x - x0, ty = y - y0, tz = z - z0;
		int[] corners = { c[(z0 * h + y0) * w + x0], c[(z0 * h + y0) * w + x1], c[(z0 * h + y1) * w + x0],
				c[(z0 * h + y1) * w + x1], c[(z1 * h + y0) * w + x0], c[(z1 * h + y0) * w + x1],
				c[(z1 * h + y1) * w + x0], c[(z1 * h + y1) * w + x1] };
		float[] weights = { (1 - tx) * (1 - ty) * (1 - tz), tx * (1 - ty) * (1 - tz), (1 - tx) * ty * (1 - tz),
				tx * ty * (1 - tz), (1 - tx) * (1 - ty) * tz, tx * (1 - ty) * tz, (1 - tx) * ty * tz, tx * ty * tz };
		float r = 0, g = 0, b = 0;
		for (int k = 0; k < 8; k++) {
			r += weights[k] * ((corners[k] >> 16) & 0xff);
			g += weights[k] * ((corners[k] >> 8) & 0xff);
			b += weights[k] * (corners[k] & 0xff);
		}
		out[offset] = r / 255f;
		out[offset + 1] = g / 255f;
		out[offset + 2] = b / 255f;
	}

	/* Trilinear interpolation (clamped at the borders)! */
	/* Trilinear interpolation in double (for the measurements, clamped at the borders)! */
	static double sampleDouble(float[] f, int w, int h, int d, double x, double y, double z) {
		x = Math.max(0, Math.min(w - 1, x));
		y = Math.max(0, Math.min(h - 1, y));
		z = Math.max(0, Math.min(d - 1, z));
		int x0 = (int) x, y0 = (int) y, z0 = (int) z;
		int x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1), z1 = Math.min(d - 1, z0 + 1);
		double tx = x - x0, ty = y - y0, tz = z - z0;
		double c00 = f[(z0 * h + y0) * w + x0] * (1 - tx) + f[(z0 * h + y0) * w + x1] * tx;
		double c10 = f[(z0 * h + y1) * w + x0] * (1 - tx) + f[(z0 * h + y1) * w + x1] * tx;
		double c01 = f[(z1 * h + y0) * w + x0] * (1 - tx) + f[(z1 * h + y0) * w + x1] * tx;
		double c11 = f[(z1 * h + y1) * w + x0] * (1 - tx) + f[(z1 * h + y1) * w + x1] * tx;
		double c0 = c00 * (1 - ty) + c10 * ty;
		double c1 = c01 * (1 - ty) + c11 * ty;
		return c0 * (1 - tz) + c1 * tz;
	}

	static float sample(float[] f, int w, int h, int d, float x, float y, float z) {
		x = Math.max(0, Math.min(w - 1, x));
		y = Math.max(0, Math.min(h - 1, y));
		z = Math.max(0, Math.min(d - 1, z));
		int x0 = (int) x, y0 = (int) y, z0 = (int) z;
		int x1 = Math.min(w - 1, x0 + 1), y1 = Math.min(h - 1, y0 + 1), z1 = Math.min(d - 1, z0 + 1);
		float tx = x - x0, ty = y - y0, tz = z - z0;
		float c00 = f[(z0 * h + y0) * w + x0] * (1 - tx) + f[(z0 * h + y0) * w + x1] * tx;
		float c10 = f[(z0 * h + y1) * w + x0] * (1 - tx) + f[(z0 * h + y1) * w + x1] * tx;
		float c01 = f[(z1 * h + y0) * w + x0] * (1 - tx) + f[(z1 * h + y0) * w + x1] * tx;
		float c11 = f[(z1 * h + y1) * w + x0] * (1 - tx) + f[(z1 * h + y1) * w + x1] * tx;
		float c0 = c00 * (1 - ty) + c10 * ty;
		float c1 = c01 * (1 - ty) + c11 * ty;
		return c0 * (1 - tz) + c1 * tz;
	}

	private void notifyListener() {
		Runnable listener = updateListener;
		if (listener != null) {
			listener.run();
		}
	}

	/* Updates the info of the surface, e.g. for a new detail of a pyramid (see PyramidDetail) */
	void fireUpdate() {
		notifyListener();
	}

	/* A separable Gaussian filter (sigma in voxels, clamped at the borders)! */
	static float[] gaussian(float[] values, int w, int h, int d, float sigma) {
		int radius = Math.max(1, (int) Math.ceil(2.5 * sigma));
		/* The kernel and the sums in double (the result is stored as float) */
		double[] kernel = new double[2 * radius + 1];
		double sum = 0;
		for (int i = -radius; i <= radius; i++) {
			kernel[i + radius] = Math.exp(-(i * i) / (2.0 * sigma * sigma));
			sum += kernel[i + radius];
		}
		for (int i = 0; i < kernel.length; i++) {
			kernel[i] /= sum;
		}
		float[] a = values.clone();
		float[] b = new float[values.length];
		int[] dims = { w, h, d };
		int[] strides = { 1, w, w * h };
		for (int axis = 0; axis < 3; axis++) {
			int n = dims[axis];
			if (n < 2) {
				continue;
			}
			int stride = strides[axis];
			float[] src = a, dst = b;
			/* Each value of the pass from the values before it (in parallel: ranges of the values) */
			forRanges(a.length, (from, to) -> {
				for (int i = from; i < to; i++) {
					int pos = (i / stride) % n;
					int base = i - pos * stride;
					double value = 0;
					for (int k = -radius; k <= radius; k++) {
						int p = Math.max(0, Math.min(n - 1, pos + k));
						value += kernel[k + radius] * src[base + p * stride];
					}
					dst[i] = (float) value;
				}
			});
			float[] t = a;
			a = b;
			b = t;
		}
		return a;
	}

	/* A mesh with vertices (x, y, z) and triangles (vertex indices)! */
	static class Mesh {
		float[] vertices;
		int[] triangles;
	}

	/*
	 * Surface Nets: one vertex per cell with a sign change (the mean of the edge
	 * intersections) and a quad for each edge with a sign change (the four cells
	 * around the edge). The stack is padded with values below the iso value, so
	 * the surface is closed at the borders of the stack. Faces are oriented to the
	 * lower values (outside)!
	 */
	static Mesh surfaceNets(float[] f, int w, int h, int d, float iso) {
		float min = minMax(f)[0];
		return surfaceNets(f, w, h, d, iso, Math.min(min, iso) - 1, 0, 0, 0, null);
	}

	/*
	 * The same for a box of a larger stack (a block of a pyramid, see
	 * PyramidMeasure): the vertices in voxels of the stack (the box at ox, oy,
	 * oz), padded with the outside value (that of the whole stack), cells: the cell
	 * of each vertex (the index of the cell grid of the box, x and y from -1) or null
	 */
	static Mesh surfaceNets(float[] f, int w, int h, int d, float iso, float outside, int ox, int oy, int oz,
			IntList cells) {
		int cw = w + 1;
		int ch = h + 1;
		int cd = d + 1;
		int[] cellVertex = new int[cw * ch * cd];
		/*
		 * In parallel: slabs of cells (z), joined in their order (the same vertices and
		 * triangles in the same order as one scan)
		 */
		long size = (long) cw * ch * cd;
		int slabs = size < PARALLEL_CELLS ? 1 : Math.min(cd, 4 * Runtime.getRuntime().availableProcessors());
		int[] from = new int[slabs + 1];
		for (int k = 0; k <= slabs; k++) {
			from[k] = (int) ((long) cd * k / slabs);
		}
		FloatList[] slabVertices = new FloatList[slabs];
		IntList[] slabCells = new IntList[slabs];
		int[] offset = new int[slabs + 1];
		java.util.stream.IntStream.range(0, slabs).parallel().forEach(k -> {
			FloatList vertices = new FloatList();
			IntList slabCell = cells != null ? new IntList() : null;
			float[] v = new float[8];
			int count = 0;
			Arrays.fill(cellVertex, from[k] * ch * cw, from[k + 1] * ch * cw, -1);
			for (int z = from[k] - 1; z < from[k + 1] - 1; z++) {
				for (int y = -1; y < h; y++) {
					for (int x = -1; x < w; x++) {
						int mask = 0;
						for (int i = 0; i < 8; i++) {
							v[i] = value(f, w, h, d, x + (i & 1), y + ((i >> 1) & 1), z + ((i >> 2) & 1), outside);
							if (v[i] >= iso) {
								mask |= 1 << i;
							}
						}
						if (mask == 0 || mask == 255) {
							continue;
						}
						float px = 0, py = 0, pz = 0;
						int crossings = 0;
						for (int[] edge : CELL_EDGES) {
							float va = v[edge[0]];
							float vb = v[edge[1]];
							if ((va >= iso) == (vb >= iso)) {
								continue;
							}
							float t = (iso - va) / (vb - va);
							int a = edge[0];
							int b = edge[1];
							px += (a & 1) + t * ((b & 1) - (a & 1));
							py += ((a >> 1) & 1) + t * (((b >> 1) & 1) - ((a >> 1) & 1));
							pz += ((a >> 2) & 1) + t * (((b >> 2) & 1) - ((a >> 2) & 1));
							crossings++;
						}
						vertices.add((x + ox) + px / crossings, (y + oy) + py / crossings, (z + oz) + pz / crossings);
						/* The index in the slab (the offset of the slab is added below) */
						cellVertex[((z + 1) * ch + (y + 1)) * cw + (x + 1)] = count++;
						if (slabCell != null) {
							slabCell.add(((z + 1) * ch + (y + 1)) * cw + (x + 1));
						}
					}
				}
			}
			slabVertices[k] = vertices;
			slabCells[k] = slabCell;
			offset[k + 1] = count;
		});
		for (int k = 0; k < slabs; k++) {
			offset[k + 1] += offset[k];
		}
		float[] vertices = new float[offset[slabs] * 3];
		java.util.stream.IntStream.range(0, slabs).parallel().forEach(k -> {
			int o = offset[k];
			if (o > 0) {
				for (int i = from[k] * ch * cw, end = from[k + 1] * ch * cw; i < end; i++) {
					if (cellVertex[i] >= 0) {
						cellVertex[i] += o;
					}
				}
			}
			float[] part = slabVertices[k].toArray();
			System.arraycopy(part, 0, vertices, o * 3, part.length);
			slabVertices[k] = null;
		});
		if (cells != null) {
			for (IntList c : slabCells) {
				for (int i = 0; i < c.size(); i++) {
					cells.add(c.get(i));
				}
			}
		}
		IntList[] slabTriangles = new IntList[slabs];
		java.util.stream.IntStream.range(0, slabs).parallel().forEach(k -> {
			IntList triangles = new IntList();
			int[] p = new int[3];
			int[] q = new int[4];
			for (int z = from[k] - 1; z < from[k + 1] - 1; z++) {
				for (int y = -1; y < h; y++) {
					for (int x = -1; x < w; x++) {
						float a = value(f, w, h, d, x, y, z, outside);
						p[0] = x;
						p[1] = y;
						p[2] = z;
						for (int axis = 0; axis < 3; axis++) {
							int u = (axis + 1) % 3;
							int vv = (axis + 2) % 3;
							if (p[u] < 0 || p[vv] < 0) {
								continue;
							}
							float b = value(f, w, h, d, x + (axis == 0 ? 1 : 0), y + (axis == 1 ? 1 : 0),
									z + (axis == 2 ? 1 : 0), outside);
							boolean inside = a >= iso;
							if (inside == (b >= iso)) {
								continue;
							}
							/* The four cells around the edge (counter clockwise in the u, v plane)! */
							q[0] = cell(cellVertex, cw, ch, p, -1, -1, u, vv, 0, 0);
							q[1] = cell(cellVertex, cw, ch, p, -1, -1, u, vv, 1, 0);
							q[2] = cell(cellVertex, cw, ch, p, -1, -1, u, vv, 1, 1);
							q[3] = cell(cellVertex, cw, ch, p, -1, -1, u, vv, 0, 1);
							if (q[0] < 0 || q[1] < 0 || q[2] < 0 || q[3] < 0) {
								continue;
							}
							if (!inside) {
								int t = q[1];
								q[1] = q[3];
								q[3] = t;
							}
							/* Split the quad along the shorter diagonal! */
							if (distance(vertices, q[0], q[2]) <= distance(vertices, q[1], q[3])) {
								triangles.add(q[0], q[1], q[2]);
								triangles.add(q[0], q[2], q[3]);
							} else {
								triangles.add(q[0], q[1], q[3]);
								triangles.add(q[1], q[2], q[3]);
							}
						}
					}
				}
			}
			slabTriangles[k] = triangles;
		});
		int total = 0;
		for (IntList t : slabTriangles) {
			total += t.size();
		}
		int[] triangles = new int[total];
		for (int k = 0, o = 0; k < slabs; k++) {
			int[] part = slabTriangles[k].toArray();
			slabTriangles[k] = null;
			System.arraycopy(part, 0, triangles, o, part.length);
			o += part.length;
		}
		Mesh mesh = new Mesh();
		mesh.vertices = vertices;
		mesh.triangles = triangles;
		return mesh;
	}

	/* Cells from which Surface Nets runs in slabs in parallel (smaller boxes, e.g. of a pyramid, in one scan) */
	private static final long PARALLEL_CELLS = 4_000_000;

	/* A range of indices (from inclusive, to exclusive) */
	interface Range {
		void run(int from, int to);
	}

	/* Runs ranges of 0 - n in parallel (ranges of grain indices at least; one range below 2^20 / grain ranges) */
	static void forRanges(int n, int grain, Range range) {
		if ((long) n * grain < (1 << 20) || n < 2) {
			range.run(0, n);
			return;
		}
		int parts = Math.min(n, 8 * Runtime.getRuntime().availableProcessors());
		java.util.stream.IntStream.range(0, parts).parallel()
				.forEach(k -> range.run((int) ((long) n * k / parts), (int) ((long) n * (k + 1) / parts)));
	}

	/* Ranges of values (see forRanges) */
	static void forRanges(int n, Range range) {
		forRanges(n, 1, range);
	}

	/* The minimum and the maximum of the values (in parallel; the same result in any order) */
	static float[] minMax(float[] f) {
		int parts = f.length < (1 << 20) ? 1 : 8 * Runtime.getRuntime().availableProcessors();
		float[][] r = new float[parts][];
		java.util.stream.IntStream.range(0, parts).parallel().forEach(k -> {
			float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
			for (int i = (int) ((long) f.length * k / parts), end = (int) ((long) f.length * (k + 1) / parts); i < end; i++) {
				min = Math.min(min, f[i]);
				max = Math.max(max, f[i]);
			}
			r[k] = new float[] { min, max };
		});
		float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
		for (float[] m : r) {
			min = Math.min(min, m[0]);
			max = Math.max(max, m[1]);
		}
		return new float[] { min, max };
	}

	/* The vertex of the cell p minus du * e_u minus dv * e_v! */
	private static int cell(int[] cellVertex, int cw, int ch, int[] p, int su, int sv, int u, int v, int du, int dv) {
		int[] c = { p[0], p[1], p[2] };
		c[u] += su * du;
		c[v] += sv * dv;
		return cellVertex[((c[2] + 1) * ch + (c[1] + 1)) * cw + (c[0] + 1)];
	}

	private static float value(float[] f, int w, int h, int d, int x, int y, int z, float outside) {
		if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d) {
			return outside;
		}
		return f[(z * h + y) * w + x];
	}

	private static float distance(float[] v, int a, int b) {
		float dx = v[a * 3] - v[b * 3];
		float dy = v[a * 3 + 1] - v[b * 3 + 1];
		float dz = v[a * 3 + 2] - v[b * 3 + 2];
		return dx * dx + dy * dy + dz * dz;
	}

	/* Taubin smoothing (lambda/mu) smooths the mesh without shrinking it! */
	static void taubinSmoothing(Mesh mesh, int iterations) {
		if (iterations <= 0 || mesh.triangles.length == 0) {
			return;
		}
		int n = mesh.vertices.length / 3;
		int[] tri = mesh.triangles;
		int[] degree = new int[n + 1];
		for (int i = 0; i < tri.length; i += 3) {
			degree[tri[i]] += 2;
			degree[tri[i + 1]] += 2;
			degree[tri[i + 2]] += 2;
		}
		int[] start = new int[n + 1];
		for (int i = 0; i < n; i++) {
			start[i + 1] = start[i] + degree[i];
		}
		int[] neighbors = new int[start[n]];
		int[] fill = Arrays.copyOf(start, n);
		for (int i = 0; i < tri.length; i += 3) {
			int a = tri[i], b = tri[i + 1], c = tri[i + 2];
			neighbors[fill[a]++] = b;
			neighbors[fill[a]++] = c;
			neighbors[fill[b]++] = a;
			neighbors[fill[b]++] = c;
			neighbors[fill[c]++] = a;
			neighbors[fill[c]++] = b;
		}
		float[] p = mesh.vertices;
		float[] next = new float[p.length];
		for (int it = 0; it < iterations; it++) {
			for (float factor : new float[] { 0.5f, -0.53f }) {
				/* Each vertex from the positions before (in parallel: ranges of the vertices) */
				float[] src = p, dst = next;
				forRanges(n, 8, (from, to) -> {
					for (int i = from; i < to; i++) {
						int s = start[i], e = start[i + 1];
						if (e == s) {
							dst[i * 3] = src[i * 3];
							dst[i * 3 + 1] = src[i * 3 + 1];
							dst[i * 3 + 2] = src[i * 3 + 2];
							continue;
						}
						float ax = 0, ay = 0, az = 0;
						for (int k = s; k < e; k++) {
							int j = neighbors[k];
							ax += src[j * 3];
							ay += src[j * 3 + 1];
							az += src[j * 3 + 2];
						}
						int m = e - s;
						dst[i * 3] = src[i * 3] + factor * (ax / m - src[i * 3]);
						dst[i * 3 + 1] = src[i * 3 + 1] + factor * (ay / m - src[i * 3 + 1]);
						dst[i * 3 + 2] = src[i * 3 + 2] + factor * (az / m - src[i * 3 + 2]);
					}
				});
				float[] t = p;
				p = next;
				next = t;
			}
		}
		mesh.vertices = p;
	}

	/*
	 * The world coordinates (pixel units, octant: from the origin) and the vertex
	 * normals. Like in ImageJ the first image row is at the top, else flipped. The
	 * mirroring reverses the orientation of the triangles!
	 */
	private void bake(boolean flip) {
		bakedFlip = flip;
		if (meshVertices == null) {
			positions = null;
			normals = null;
			indices = null;
			return;
		}
		int n = meshVertices.length / 3;
		float[] pos = new float[n * 3];
		for (int i = 0; i < n; i++) {
			pos[i * 3] = (meshVertices[i * 3] + 0.5f) * stepX;
			float y = (meshVertices[i * 3 + 1] + 0.5f) * stepY;
			pos[i * 3 + 1] = flip ? y : height - y;
			pos[i * 3 + 2] = (meshVertices[i * 3 + 2] + 0.5f) * (float) stepZ;
		}
		int[] idx = meshTriangles.clone();
		if (!flip) {
			for (int i = 0; i < idx.length; i += 3) {
				int t = idx[i + 1];
				idx[i + 1] = idx[i + 2];
				idx[i + 2] = t;
			}
		}
		positions = pos;
		indices = idx;
		normals = computeNormals(pos, idx);
		hiddenTriangles = hidden(meshVertices, meshTriangles, nx, ny, nz);
	}

	/* Area weighted vertex normals! */
	static float[] computeNormals(float[] pos, int[] idx) {
		float[] nor = new float[pos.length];
		for (int i = 0; i < idx.length; i += 3) {
			int a = idx[i] * 3, b = idx[i + 1] * 3, c = idx[i + 2] * 3;
			float ux = pos[b] - pos[a], uy = pos[b + 1] - pos[a + 1], uz = pos[b + 2] - pos[a + 2];
			float vx = pos[c] - pos[a], vy = pos[c + 1] - pos[a + 1], vz = pos[c + 2] - pos[a + 2];
			float nx = uy * vz - uz * vy;
			float ny = uz * vx - ux * vz;
			float nz = ux * vy - uy * vx;
			for (int k : new int[] { a, b, c }) {
				nor[k] += nx;
				nor[k + 1] += ny;
				nor[k + 2] += nz;
			}
		}
		for (int i = 0; i < nor.length; i += 3) {
			float l = (float) Math.sqrt(nor[i] * nor[i] + nor[i + 1] * nor[i + 1] + nor[i + 2] * nor[i + 2]);
			if (l > 0) {
				nor[i] /= l;
				nor[i + 1] /= l;
				nor[i + 2] /= l;
			}
		}
		return nor;
	}

	/**
	 * Must be called if the OpenGL context has been created again.
	 */
	public synchronized void contextLost() {
		hasBuffers = false;
		upload = positions != null;
	}

	/**
	 * Returns true if an iso surface is loaded and displayed.
	 */
	public synchronized boolean isDisplayed() {
		return show && (data != null || meshOnly);
	}

	/**
	 * Renders the iso surface (Cartesian: centered at the origin, octant: from the
	 * origin).
	 */
	/* The surface itself is not drawn (e.g., only the measured volumes are shown) */
	private volatile boolean surfaceHidden;
	/* A detail at a higher resolution of a pyramid is drawn instead of the surface (see PyramidDetail) */
	private volatile boolean coveredByDetail;

	/* The surface is drawn by a detail of a pyramid (see PyramidDetail) */
	void setCoveredByDetail(boolean covered) {
		coveredByDetail = covered;
	}

	/* The material of a detail (the color of the surface and its opacity), null if the surface is not shown */
	synchronized float[] detailMaterial() {
		if (!show || surfaceHidden) {
			return null;
		}
		float[] c = getRenderColor();
		return new float[] { c[0], c[1], c[2], opacity };
	}

	/**
	 * Hides only the drawing of the surface (the data, the measurements and their
	 * display stay), e.g., to show only the measured volumes.
	 */
	public void setSurfaceHidden(boolean hidden) {
		surfaceHidden = hidden;
	}

	/** Returns true if the drawing of the surface is hidden (see setSurfaceHidden). */
	public boolean isSurfaceHidden() {
		return surfaceHidden;
	}

	public synchronized void render(GL2 gl, boolean cartesian) {
		if (positions != null && bakedFlip != HeightMaps.isFlipVertically()) {
			bake(HeightMaps.isFlipVertically());
			upload = true;
			if (computedClip != null) {
				update(); // the cut planes depend on the orientation
			}
		}
		if (colorsDirty) {
			ensureColors();
			upload = true;
		}
		if (upload) {
			uploadBuffers(gl);
		}
		if (!show || !hasBuffers || indexCount == 0 || surfaceHidden || coveredByDetail) {
			return;
		}
		float d = depth * zScale;
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_LIGHTING_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT
				| GL2.GL_DEPTH_BUFFER_BIT | GL2.GL_POLYGON_BIT | GL2.GL_LINE_BIT);
		gl.glPushMatrix();
		if (cartesian) {
			gl.glTranslatef(-width / 2, -height / 2, -d / 2);
		}
		gl.glScalef(1, 1, zScale);

		gl.glDisable(GL.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL2.GL_COLOR_MATERIAL);
		gl.glEnable(GL2.GL_LIGHTING);
		gl.glEnable(GL2.GL_NORMALIZE);
		gl.glShadeModel(GL2.GL_SMOOTH);
		gl.glLightModeli(GL2.GL_LIGHT_MODEL_TWO_SIDE, GL.GL_TRUE);
		gl.glLightModelfv(GL2.GL_LIGHT_MODEL_AMBIENT, new float[] { 0.25f, 0.25f, 0.25f, 1 }, 0);
		if (headLight) {
			/* A directional light from the viewer (in eye coordinates)! */
			for (int i = 0; i < 4; i++) {
				gl.glDisable(GL2.GL_LIGHT0 + i);
			}
			int light = GL2.GL_LIGHT0 + 7;
			gl.glMatrixMode(GL2.GL_MODELVIEW);
			gl.glPushMatrix();
			gl.glLoadIdentity();
			gl.glLightfv(light, GL2.GL_POSITION, new float[] { 0.3f, 0.4f, 1, 0 }, 0);
			gl.glPopMatrix();
			gl.glLightfv(light, GL2.GL_AMBIENT, new float[] { 0, 0, 0, 1 }, 0);
			gl.glLightfv(light, GL2.GL_DIFFUSE, new float[] { 0.85f, 0.85f, 0.85f, 1 }, 0);
			gl.glLightfv(light, GL2.GL_SPECULAR, new float[] { 0.6f, 0.6f, 0.6f, 1 }, 0);
			gl.glEnable(light);
		}
		float[] c = getRenderColor();
		float[] material = { c[0], c[1], c[2], opacity };
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_AMBIENT, material, 0);
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_DIFFUSE, material, 0);
		gl.glMaterialfv(GL.GL_FRONT_AND_BACK, GL2.GL_SPECULAR, new float[] { 0.35f, 0.35f, 0.35f, 1 }, 0);
		gl.glMaterialf(GL.GL_FRONT_AND_BACK, GL2.GL_SHININESS, 48);

		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[0]);
		gl.glVertexPointer(3, GL.GL_FLOAT, 0, 0);
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[1]);
		gl.glNormalPointer(GL.GL_FLOAT, 0, 0);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, buffers[2]);
		gl.glEnableClientState(GL2.GL_VERTEX_ARRAY);
		gl.glEnableClientState(GL2.GL_NORMAL_ARRAY);
		if (hasColorBuffer) {
			/* The vertex colors (with the opacity) are the ambient and diffuse material! */
			gl.glEnable(GL2.GL_COLOR_MATERIAL);
			gl.glColorMaterial(GL.GL_FRONT_AND_BACK, GL2.GL_AMBIENT_AND_DIFFUSE);
			gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[3]);
			gl.glColorPointer(4, GL.GL_FLOAT, 0, 0);
			gl.glEnableClientState(GL2.GL_COLOR_ARRAY);
		}
		if (opacity < 1 || (hasColorBuffer && vertexAlpha != null)) {
			/* Transparent: the back faces first, then the front faces! */
			gl.glEnable(GL.GL_BLEND);
			gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
			gl.glDepthMask(false);
			gl.glEnable(GL.GL_CULL_FACE);
			gl.glCullFace(GL.GL_FRONT);
			gl.glDrawElements(GL.GL_TRIANGLES, indexCount, GL.GL_UNSIGNED_INT, 0);
			gl.glCullFace(GL.GL_BACK);
			gl.glDrawElements(GL.GL_TRIANGLES, indexCount, GL.GL_UNSIGNED_INT, 0);
		} else {
			gl.glDisable(GL.GL_BLEND);
			gl.glDrawElements(GL.GL_TRIANGLES, indexCount, GL.GL_UNSIGNED_INT, 0);
		}
		if (wireframe) {
			/* The triangles as lines in front of the surface (without lighting and colors)! */
			gl.glDisableClientState(GL2.GL_COLOR_ARRAY);
			gl.glDisableClientState(GL2.GL_NORMAL_ARRAY);
			gl.glDisable(GL2.GL_LIGHTING);
			gl.glDisable(GL2.GL_COLOR_MATERIAL);
			gl.glDisable(GL.GL_CULL_FACE);
			gl.glDepthMask(false);
			gl.glEnable(GL.GL_BLEND);
			gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
			gl.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_LINE);
			gl.glEnable(GL2.GL_POLYGON_OFFSET_LINE);
			gl.glPolygonOffset(-1, -2);
			gl.glLineWidth(1);
			gl.glColor4f(wireframeColor[0], wireframeColor[1], wireframeColor[2], Math.max(0.35f, opacity));
			gl.glDrawElements(GL.GL_TRIANGLES, indexCount, GL.GL_UNSIGNED_INT, 0);
		}
		gl.glDisableClientState(GL2.GL_VERTEX_ARRAY);
		gl.glDisableClientState(GL2.GL_NORMAL_ARRAY);
		gl.glDisableClientState(GL2.GL_COLOR_ARRAY);
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, 0);

		gl.glPopMatrix();
		gl.glPopAttrib();
	}

	private void uploadBuffers(GL2 gl) {
		upload = false;
		if (hasBuffers) {
			gl.glDeleteBuffers(4, buffers, 0);
			hasBuffers = false;
		}
		hasColorBuffer = false;
		indexCount = 0;
		if (positions == null || indices == null || indices.length == 0) {
			return;
		}
		gl.glGenBuffers(4, buffers, 0);
		FloatBuffer pos = Buffers.newDirectFloatBuffer(positions);
		FloatBuffer nor = Buffers.newDirectFloatBuffer(normals);
		int[] drawn = visibleIndices();
		IntBuffer idx = Buffers.newDirectIntBuffer(drawn);
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[0]);
		gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) positions.length * 4, pos, GL.GL_STATIC_DRAW);
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[1]);
		gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) normals.length * 4, nor, GL.GL_STATIC_DRAW);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, buffers[2]);
		gl.glBufferData(GL.GL_ELEMENT_ARRAY_BUFFER, (long) drawn.length * 4, idx, GL.GL_STATIC_DRAW);
		if (vertexColors != null && vertexColors.length == positions.length) {
			/* RGBA with the opacity! */
			int n = vertexColors.length / 3;
			FloatBuffer col = Buffers.newDirectFloatBuffer(n * 4);
			for (int i = 0; i < n; i++) {
				float a = vertexAlpha != null && vertexAlpha.length == n ? opacity * vertexAlpha[i] : opacity;
				col.put(vertexColors[i * 3]).put(vertexColors[i * 3 + 1]).put(vertexColors[i * 3 + 2]).put(a);
			}
			col.rewind();
			gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[3]);
			gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) n * 16, col, GL.GL_STATIC_DRAW);
			hasColorBuffer = true;
		}
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
		gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, 0);
		hasBuffers = true;
		indexCount = drawn.length;
	}

	/* The indices of the triangles which are not removed (see removeSurface) */
	private int[] visibleIndices() {
		java.util.BitSet hidden = hiddenTriangles;
		if (hidden == null || hidden.isEmpty()) {
			return indices;
		}
		int n = indices.length / 3;
		int[] out = new int[(n - hidden.cardinality()) * 3];
		int k = 0;
		for (int t = 0; t < n && k < out.length; t++) {
			if (!hidden.get(t)) {
				out[k++] = indices[t * 3];
				out[k++] = indices[t * 3 + 1];
				out[k++] = indices[t * 3 + 2];
			}
		}
		return k == out.length ? out : java.util.Arrays.copyOf(out, k);
	}

	/* ------------------------- The removed parts of the surface ------------------------- */

	/* The size of the grid of the keys: the voxels of the stack (else of the data) */
	private int[] removalGrid() {
		if (image != null) {
			return new int[] { image.getWidth(), image.getHeight(), image.getNSlices() };
		}
		return new int[] { Math.max(1, nx), Math.max(1, ny), Math.max(1, nz) };
	}

	/* The key of the voxel at a relative position (0 - 1) */
	synchronized long removalKey(double rx, double ry, double rz) {
		int[] g = removalGrid();
		long x = Math.max(0, Math.min(g[0] - 1, (long) Math.floor(rx * g[0])));
		long y = Math.max(0, Math.min(g[1] - 1, (long) Math.floor(ry * g[1])));
		long z = Math.max(0, Math.min(g[2] - 1, (long) Math.floor(rz * g[2])));
		return (z * g[1] + y) * g[0] + x;
	}

	/*
	 * The keys of triangles of a mesh (voxel coordinates of a grid nx, ny, nz):
	 * the voxels of the centers and, for triangles larger than a voxel of the
	 * stack (a reduced display), all voxels of their box
	 */
	synchronized java.util.Set<Long> removalKeys(float[] v, int[] t, int mnx, int mny, int mnz, int[] triangles) {
		java.util.Set<Long> keys = new java.util.HashSet<>();
		int[] g = removalGrid();
		for (int k : triangles) {
			double cx = 0, cy = 0, cz = 0;
			double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, z0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE, z1 = -Double.MAX_VALUE;
			for (int c = 0; c < 3; c++) {
				int a = t[k * 3 + c] * 3;
				double rx = (v[a] + 0.5) / mnx, ry = (v[a + 1] + 0.5) / mny, rz = (v[a + 2] + 0.5) / mnz;
				cx += rx / 3;
				cy += ry / 3;
				cz += rz / 3;
				x0 = Math.min(x0, rx);
				x1 = Math.max(x1, rx);
				y0 = Math.min(y0, ry);
				y1 = Math.max(y1, ry);
				z0 = Math.min(z0, rz);
				z1 = Math.max(z1, rz);
			}
			keys.add(removalKey(cx, cy, cz));
			int ix0 = (int) Math.floor(x0 * g[0]), ix1 = (int) Math.floor(x1 * g[0]);
			int iy0 = (int) Math.floor(y0 * g[1]), iy1 = (int) Math.floor(y1 * g[1]);
			int iz0 = (int) Math.floor(z0 * g[2]), iz1 = (int) Math.floor(z1 * g[2]);
			/* A triangle of a reduced mesh: the voxels of its box (at most 4 x 4 x 4) */
			if ((ix1 - ix0) * (iy1 - iy0) * (iz1 - iz0) > 0 && ix1 - ix0 <= 4 && iy1 - iy0 <= 4 && iz1 - iz0 <= 4
					&& (mnx < g[0] || mny < g[1] || mnz < g[2])) {
				for (int z = iz0; z <= iz1; z++) {
					for (int y = iy0; y <= iy1; y++) {
						for (int x = ix0; x <= ix1; x++) {
							keys.add(removalKey((x + 0.5) / g[0], (y + 0.5) / g[1], (z + 0.5) / g[2]));
						}
					}
				}
			}
		}
		return keys;
	}

	/* The removed triangles of a mesh (the center in a removed voxel) or null */
	private java.util.BitSet hidden(float[] v, int[] t, int mnx, int mny, int mnz) {
		if (removedVoxels.isEmpty() || v == null || t == null) {
			return null;
		}
		java.util.BitSet bits = new java.util.BitSet(t.length / 3);
		for (int k = 0; k < t.length / 3; k++) {
			double cx = 0, cy = 0, cz = 0;
			for (int c = 0; c < 3; c++) {
				int a = t[k * 3 + c] * 3;
				cx += (v[a] + 0.5) / mnx / 3;
				cy += (v[a + 1] + 0.5) / mny / 3;
				cz += (v[a + 2] + 0.5) / mnz / 3;
			}
			if (removedVoxels.contains(removalKey(cx, cy, cz))) {
				bits.set(k);
			}
		}
		return bits;
	}

	/* A change of the removed parts: the hidden triangles of the display again */
	private void removedChanged() {
		removedVersion++;
		hiddenTriangles = hidden(meshVertices, meshTriangles, nx, ny, nz);
		upload = true;
	}

	private void resetRemoved() {
		removedVoxels.clear();
		removedUndo.clear();
		removedRedo.clear();
		removing = null;
		removedVersion++;
		hiddenTriangles = null;
	}

	/*
	 * Removes parts of the surface (keys of voxels, see removalKeys): one
	 * operation for undo, or a part of the operation started with beginRemoval;
	 * false if they were already removed
	 */
	synchronized boolean removeSurface(java.util.Set<Long> keys) {
		java.util.Set<Long> added = new java.util.HashSet<>();
		for (long k : keys) {
			if (removedVoxels.add(k)) {
				added.add(k);
			}
		}
		if (added.isEmpty()) {
			return false;
		}
		if (removing != null) {
			removing.addAll(added);
		} else {
			removedUndo.push(added.stream().mapToLong(Long::longValue).toArray());
			removedRedo.clear();
		}
		removedChanged();
		return true;
	}

	/* Starts an operation of several removals (e.g., a stroke of the eraser) */
	synchronized void beginRemoval() {
		removing = new java.util.HashSet<>();
	}

	/* Ends the operation of several removals (one step of undo) */
	synchronized void endRemoval() {
		if (removing != null && !removing.isEmpty()) {
			removedUndo.push(removing.stream().mapToLong(Long::longValue).toArray());
			removedRedo.clear();
		}
		removing = null;
	}

	/**
	 * Undoes the last removal of a part of the surface (see the Surface Eraser and
	 * "Remove Surface of the Area" of the Measure tab).
	 *
	 * @return true if a removal has been undone
	 */
	public synchronized boolean undoRemoval() {
		endRemoval();
		long[] op = removedUndo.poll();
		if (op == null) {
			return false;
		}
		if (op.length > 0 && op[0] == Long.MIN_VALUE) {
			/* A restore of all parts: removed again */
			for (int i = 1; i < op.length; i++) {
				removedVoxels.add(op[i]);
			}
		} else {
			for (long k : op) {
				removedVoxels.remove(k);
			}
		}
		removedRedo.push(op);
		removedChanged();
		return true;
	}

	/**
	 * Redoes the last undone removal.
	 *
	 * @return true if a removal has been redone
	 */
	public synchronized boolean redoRemoval() {
		long[] op = removedRedo.poll();
		if (op == null) {
			return false;
		}
		if (op.length > 0 && op[0] == Long.MIN_VALUE) {
			for (int i = 1; i < op.length; i++) {
				removedVoxels.remove(op[i]);
			}
		} else {
			for (long k : op) {
				removedVoxels.add(k);
			}
		}
		removedUndo.push(op);
		removedChanged();
		return true;
	}

	/**
	 * Restores the whole surface (all removed parts; an operation of undo, too).
	 */
	public synchronized void restoreSurface() {
		endRemoval();
		if (removedVoxels.isEmpty()) {
			return;
		}
		long[] op = new long[removedVoxels.size() + 1];
		op[0] = Long.MIN_VALUE;
		int i = 1;
		for (long k : removedVoxels) {
			op[i++] = k;
		}
		removedVoxels.clear();
		removedUndo.push(op);
		removedRedo.clear();
		removedChanged();
	}

	/** Returns true if a removal can be undone (redone). */
	public synchronized boolean canUndoRemoval() {
		return !removedUndo.isEmpty();
	}

	/** Returns true if an undone removal can be redone. */
	public synchronized boolean canRedoRemoval() {
		return !removedRedo.isEmpty();
	}

	/** Returns true if parts of the surface are removed (cut open). */
	public synchronized boolean hasRemovedSurface() {
		return !removedVoxels.isEmpty();
	}

	/** Returns the number of the hidden (removed) triangles of the displayed surface. */
	public synchronized int getRemovedTriangles() {
		return hiddenTriangles != null ? hiddenTriangles.cardinality() : 0;
	}

	/* The selected color or the color of the LUT at the iso value! */
	private float[] getRenderColor() {
		if (lutColor && lut != null) {
			double range = displayMax > displayMin ? displayMax - displayMin : 1;
			int index = (int) Math.max(0, Math.min(255, Math.round((isoValue - displayMin) / range * 255)));
			int rgb = lut.getRGB(index);
			int r = (rgb >> 16) & 0xff, g = (rgb >> 8) & 0xff, b = rgb & 0xff;
			/* A gray LUT: the default color, else the surface is too dark! */
			if (!(r == g && g == b)) {
				return new float[] { r / 255f, g / 255f, b / 255f };
			}
			return DEFAULT_COLOR;
		}
		return color;
	}

	/** The supported export formats (file extensions). */
	public static final String[] EXPORT_FORMATS = { "obj", "stl", "ply", "glb", "vtk" };

	/* A copy of the surface for the export (calibrated coordinates with the z scale)! */
	private static class ExportData {
		float[] positions;
		float[] normals;
		int[] indices;
		float[] color;
		float[] vertexColors; // RGB per vertex or null
		float opacity;
		String title;
		String unit;
		double isoValue = Double.NaN;
		/* The kind of the mesh in the comments of the files */
		String kind = "iso surface";
		/* u, v per vertex (v from the top of the image) and the texture image or null */
		float[] texCoords;
		java.awt.image.BufferedImage texture;
	}

	/**
	 * Exports a triangle mesh (e.g., of a height map) like the iso surface (see
	 * export). The format is selected by the file extension (see EXPORT_FORMATS).
	 * 
	 * @param file         the file
	 * @param positions    x, y, z per vertex
	 * @param indices      three vertex indices per triangle
	 * @param vertexColors r, g, b (0 - 1) per vertex or null
	 * @param kind         the kind of the mesh (for the comments of the files)
	 * @param title        the title (e.g., of the image)
	 * @param unit         the unit of the coordinates
	 * @throws IOException if the file can't be written or the format is unknown
	 */
	public static void exportMesh(File file, float[] positions, int[] indices, float[] vertexColors, String kind,
			String title, String unit) throws IOException {
		exportMesh(file, positions, indices, vertexColors, null, null, kind, title, unit);
	}

	/**
	 * Exports a triangle mesh with a texture: OBJ (with a *.png file of the
	 * texture, see the *.mtl file) and glTF binary (the texture embedded, without
	 * the vertex colors which would be multiplied with the texture). The other
	 * formats use the vertex colors.
	 * 
	 * @param texCoords u, v (0 - 1, v from the top of the image) per vertex or null
	 * @param texture   the texture image or null
	 * @see #exportMesh(File, float[], int[], float[], String, String, String)
	 */
	public static void exportMesh(File file, float[] positions, int[] indices, float[] vertexColors,
			float[] texCoords, java.awt.image.BufferedImage texture, String kind, String title, String unit)
			throws IOException {
		ExportData e = new ExportData();
		if (texCoords != null && texture != null) {
			e.texCoords = texCoords;
			e.texture = texture;
		}
		e.positions = positions;
		e.indices = indices;
		e.normals = computeNormals(positions, indices);
		e.vertexColors = vertexColors;
		e.color = DEFAULT_COLOR.clone();
		e.opacity = 1;
		e.kind = kind;
		e.title = title;
		e.unit = unit;
		String name = file.getName().toLowerCase();
		String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
		switch (extension) {
		case "obj":
			writeObj(file, e);
			break;
		case "stl":
			writeStl(file, e);
			break;
		case "ply":
			writePly(file, e);
			break;
		case "glb":
			writeGlb(file, e);
			break;
		case "vtk":
			writeVtk(file, e);
			break;
		default:
			throw new IOException("Unknown export format: " + file.getName());
		}
	}

	private ExportData exportData() throws IOException {
		ExportData e = new ExportData();
		float[] pos;
		int[] idx;
		float scale;
		float zs;
		synchronized (this) {
			if (positions == null || indices == null || indices.length == 0) {
				throw new IOException("No iso surface available!");
			}
			pos = positions;
			/* Only the visible surface (without the removed parts, see removeSurface) */
			idx = visibleIndices();
			scale = (float) pixelSize;
			zs = zScale;
			e.color = getRenderColor();
			ensureColors();
			e.vertexColors = vertexColors;
			e.opacity = opacity;
			e.title = image != null ? image.getTitle() : "iso surface";
			e.unit = unit;
			e.isoValue = isoValue;
		}
		if (idx.length == 0) {
			throw new IOException("The whole iso surface is removed (Restore Surface)!");
		}
		/* A surface cut open: only the vertices of the visible triangles (no loose vertices in the file) */
		if (idx != indices) {
			int[] map = new int[pos.length / 3];
			java.util.Arrays.fill(map, -1);
			int used = 0;
			for (int v : idx) {
				if (map[v] < 0) {
					map[v] = used++;
				}
			}
			float[] compact = new float[used * 3];
			float[] colors = e.vertexColors != null && e.vertexColors.length == pos.length ? new float[used * 3] : null;
			for (int v = 0; v < map.length; v++) {
				if (map[v] >= 0) {
					System.arraycopy(pos, v * 3, compact, map[v] * 3, 3);
					if (colors != null) {
						System.arraycopy(e.vertexColors, v * 3, colors, map[v] * 3, 3);
					}
				}
			}
			int[] remapped = new int[idx.length];
			for (int i = 0; i < idx.length; i++) {
				remapped[i] = map[idx[i]];
			}
			pos = compact;
			idx = remapped;
			if (e.vertexColors != null) {
				e.vertexColors = colors;
			}
		}
		float[] p = new float[pos.length];
		for (int i = 0; i < pos.length; i += 3) {
			p[i] = pos[i] * scale;
			p[i + 1] = pos[i + 1] * scale;
			p[i + 2] = pos[i + 2] * zs * scale;
		}
		e.positions = p;
		e.indices = idx;
		/* The normals of the scaled surface! */
		e.normals = computeNormals(p, idx);
		return e;
	}

	/**
	 * Exports the iso surface. The format is selected by the file extension (obj,
	 * stl, ply, glb or vtk, see EXPORT_FORMATS). The coordinates are calibrated
	 * (the unit of the image).
	 * 
	 * @param file the file
	 * @throws IOException if the file can't be written or the format is unknown
	 */
	public void export(File file) throws IOException {
		String name = file.getName().toLowerCase();
		String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
		switch (extension) {
		case "obj":
			exportObj(file);
			break;
		case "stl":
			exportStl(file);
			break;
		case "ply":
			exportPly(file);
			break;
		case "glb":
			exportGlb(file);
			break;
		case "vtk":
			exportVtk(file);
			break;
		default:
			throw new IOException("Unknown export format: " + file.getName());
		}
	}

	/**
	 * Exports the iso surface as a Wavefront *.obj file (with a *.mtl file for the
	 * color). The coordinates are calibrated (the unit of the image).
	 * 
	 * @param file the *.obj file
	 * @throws IOException if the file can't be written
	 */
	public void exportObj(File file) throws IOException {
		writeObj(file, exportData());
	}

	private static void writeObj(File file, ExportData e) throws IOException {
		float[] c = e.color;
		String name = file.getName();
		String base = name.toLowerCase().endsWith(".obj") ? name.substring(0, name.length() - 4) : name;
		File mtlFile = new File(file.getParentFile(), base + ".mtl");
		try (BufferedWriter out = new BufferedWriter(new FileWriter(mtlFile))) {
			out.write("# Bio7 " + e.kind + " material\n");
			out.write("newmtl isosurface\n");
			if (e.texture != null) {
				/* The texture image next to the *.obj file (white: not multiplied) */
				File textureFile = new File(file.getParentFile(), base + ".png");
				javax.imageio.ImageIO.write(e.texture, "png", textureFile);
				c = new float[] { 1, 1, 1 };
				out.write("map_Kd " + textureFile.getName() + "\n");
			}
			out.write("Ka " + c[0] * 0.25f + " " + c[1] * 0.25f + " " + c[2] * 0.25f + "\n");
			out.write("Kd " + c[0] + " " + c[1] + " " + c[2] + "\n");
			out.write("Ks 0.35 0.35 0.35\n");
			out.write("Ns 48\n");
			out.write("d " + e.opacity + "\n");
		}
		try (BufferedWriter out = new BufferedWriter(new FileWriter(file), 1 << 16)) {
			out.write("# Bio7 " + e.kind + " of " + e.title + (Double.isNaN(e.isoValue) ? "" : ", iso value " + e.isoValue)
					+ ", unit " + e.unit + "\n");
			out.write("mtllib " + mtlFile.getName() + "\n");
			out.write("o " + base.replace(' ', '_') + "\n");
			StringBuilder sb = new StringBuilder(64);
			float[] pos = e.positions;
			float[] vc = e.vertexColors;
			for (int i = 0; i < pos.length; i += 3) {
				sb.setLength(0);
				sb.append("v ").append(pos[i]).append(' ').append(pos[i + 1]).append(' ').append(pos[i + 2]);
				if (vc != null) {
					/* The vertex colors (an extension supported by, e.g., MeshLab and Blender)! */
					sb.append(' ').append(vc[i]).append(' ').append(vc[i + 1]).append(' ').append(vc[i + 2]);
				}
				sb.append('\n');
				out.write(sb.toString());
			}
			float[] nor = e.normals;
			for (int i = 0; i < nor.length; i += 3) {
				sb.setLength(0);
				sb.append("vn ").append(nor[i]).append(' ').append(nor[i + 1]).append(' ').append(nor[i + 2])
						.append('\n');
				out.write(sb.toString());
			}
			float[] uv = e.texture != null ? e.texCoords : null;
			if (uv != null) {
				/* OBJ: v from the bottom of the image */
				for (int i = 0; i < uv.length; i += 2) {
					sb.setLength(0);
					sb.append("vt ").append(uv[i]).append(' ').append(1 - uv[i + 1]).append('\n');
					out.write(sb.toString());
				}
			}
			out.write("usemtl isosurface\n");
			out.write("s 1\n");
			int[] idx = e.indices;
			String separator = uv != null ? "/" : "//";
			for (int i = 0; i < idx.length; i += 3) {
				sb.setLength(0);
				sb.append('f');
				for (int k = 0; k < 3; k++) {
					int v = idx[i + k] + 1;
					sb.append(' ').append(v).append(separator);
					if (uv != null) {
						sb.append(v).append('/');
					}
					sb.append(v);
				}
				sb.append('\n');
				out.write(sb.toString());
			}
		}
	}

	/**
	 * Exports the iso surface as a binary STL file (e.g., for 3D printing).
	 * 
	 * @param file the *.stl file
	 * @throws IOException if the file can't be written
	 */
	public void exportStl(File file) throws IOException {
		writeStl(file, exportData());
	}

	private static void writeStl(File file, ExportData e) throws IOException {
		float[] p = e.positions;
		int[] idx = e.indices;
		int triangles = idx.length / 3;
		ByteBuffer buffer = ByteBuffer.allocate(84 + triangles * 50).order(ByteOrder.LITTLE_ENDIAN);
		byte[] header = new byte[80];
		byte[] text = ("Bio7 " + e.kind + " of " + e.title + ", unit " + e.unit).getBytes(StandardCharsets.US_ASCII);
		/* A header must not start with "solid" (ASCII STL)! */
		System.arraycopy(text, 0, header, 0, Math.min(80, text.length));
		buffer.put(header);
		buffer.putInt(triangles);
		for (int i = 0; i < idx.length; i += 3) {
			int a = idx[i] * 3, b = idx[i + 1] * 3, c = idx[i + 2] * 3;
			float ux = p[b] - p[a], uy = p[b + 1] - p[a + 1], uz = p[b + 2] - p[a + 2];
			float vx = p[c] - p[a], vy = p[c + 1] - p[a + 1], vz = p[c + 2] - p[a + 2];
			float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
			float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
			if (l > 0) {
				nx /= l;
				ny /= l;
				nz /= l;
			}
			buffer.putFloat(nx).putFloat(ny).putFloat(nz);
			for (int k : new int[] { a, b, c }) {
				buffer.putFloat(p[k]).putFloat(p[k + 1]).putFloat(p[k + 2]);
			}
			buffer.putShort((short) 0);
		}
		Files.write(file.toPath(), buffer.array());
	}

	/**
	 * Exports the iso surface as a binary PLY file with normals and vertex colors
	 * (e.g., for MeshLab, CloudCompare or ParaView).
	 * 
	 * @param file the *.ply file
	 * @throws IOException if the file can't be written
	 */
	public void exportPly(File file) throws IOException {
		writePly(file, exportData());
	}

	private static void writePly(File file, ExportData e) throws IOException {
		float[] p = e.positions;
		float[] n = e.normals;
		int[] idx = e.indices;
		int vertices = p.length / 3;
		int triangles = idx.length / 3;
		String header = "ply\nformat binary_little_endian 1.0\ncomment Bio7 " + e.kind + " of " + e.title.replace('\n', ' ')
				+ (Double.isNaN(e.isoValue) ? "" : ", iso value " + e.isoValue) + ", unit " + e.unit + "\nelement vertex " + vertices
				+ "\nproperty float x\nproperty float y\nproperty float z\nproperty float nx\nproperty float ny\nproperty float nz\nproperty uchar red\nproperty uchar green\nproperty uchar blue\nelement face "
				+ triangles + "\nproperty list uchar int vertex_indices\nend_header\n";
		byte[] head = header.getBytes(StandardCharsets.US_ASCII);
		ByteBuffer buffer = ByteBuffer.allocate(head.length + vertices * 27 + triangles * 13)
				.order(ByteOrder.LITTLE_ENDIAN);
		buffer.put(head);
		byte r = (byte) Math.round(e.color[0] * 255), g = (byte) Math.round(e.color[1] * 255),
				b = (byte) Math.round(e.color[2] * 255);
		float[] vc = e.vertexColors;
		for (int i = 0; i < p.length; i += 3) {
			buffer.putFloat(p[i]).putFloat(p[i + 1]).putFloat(p[i + 2]);
			buffer.putFloat(n[i]).putFloat(n[i + 1]).putFloat(n[i + 2]);
			if (vc != null) {
				buffer.put((byte) Math.round(vc[i] * 255)).put((byte) Math.round(vc[i + 1] * 255))
						.put((byte) Math.round(vc[i + 2] * 255));
			} else {
				buffer.put(r).put(g).put(b);
			}
		}
		for (int i = 0; i < idx.length; i += 3) {
			buffer.put((byte) 3).putInt(idx[i]).putInt(idx[i + 1]).putInt(idx[i + 2]);
		}
		Files.write(file.toPath(), buffer.array());
	}

	/**
	 * Exports the iso surface as a binary glTF 2.0 file (*.glb) with normals and
	 * a material (e.g., for Blender or web viewers).
	 * 
	 * @param file the *.glb file
	 * @throws IOException if the file can't be written
	 */
	public void exportGlb(File file) throws IOException {
		writeGlb(file, exportData());
	}

	private static void writeGlb(File file, ExportData e) throws IOException {
		float[] p = e.positions;
		float[] n = e.normals;
		int[] idx = e.indices;
		int vertices = p.length / 3;
		float[] min = { Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE };
		float[] max = { -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE };
		for (int i = 0; i < p.length; i += 3) {
			for (int k = 0; k < 3; k++) {
				min[k] = Math.min(min[k], p[i + k]);
				max[k] = Math.max(max[k], p[i + k]);
			}
		}
		boolean textured = e.texture != null;
		/* With a texture without the vertex colors (they are multiplied with the texture)! */
		float[] vc = textured ? null : e.vertexColors;
		byte[] png = null;
		if (textured) {
			java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
			javax.imageio.ImageIO.write(e.texture, "png", bytes);
			png = bytes.toByteArray();
		}
		int positionBytes = p.length * 4;
		int normalBytes = n.length * 4;
		int indexBytes = idx.length * 4;
		int colorBytes = vc != null ? vc.length * 4 : 0;
		int uvBytes = textured ? e.texCoords.length * 4 : 0;
		int pngBytes = png != null ? png.length : 0;
		int colorOffset = positionBytes + normalBytes + indexBytes;
		int uvOffset = colorOffset + colorBytes;
		int pngOffset = uvOffset + uvBytes;
		/* The chunks are aligned to 4 bytes */
		int binLength = (pngOffset + pngBytes + 3) & ~3;
		/* With vertex colors or a texture the base color is white (it is multiplied)! */
		float[] c = vc != null || textured ? new float[] { 1, 1, 1 } : e.color;
		StringBuilder attributes = new StringBuilder("\"POSITION\":0,\"NORMAL\":1");
		StringBuilder views = new StringBuilder();
		views.append("{\"buffer\":0,\"byteOffset\":0,\"byteLength\":").append(positionBytes).append(",\"target\":34962},");
		views.append("{\"buffer\":0,\"byteOffset\":").append(positionBytes).append(",\"byteLength\":").append(normalBytes)
				.append(",\"target\":34962},");
		views.append("{\"buffer\":0,\"byteOffset\":").append(positionBytes + normalBytes).append(",\"byteLength\":")
				.append(indexBytes).append(",\"target\":34963}");
		StringBuilder accessors = new StringBuilder();
		accessors.append("{\"bufferView\":0,\"componentType\":5126,\"count\":").append(vertices)
				.append(",\"type\":\"VEC3\",\"min\":[").append(min[0]).append(',').append(min[1]).append(',').append(min[2])
				.append("],\"max\":[").append(max[0]).append(',').append(max[1]).append(',').append(max[2]).append("]},");
		accessors.append("{\"bufferView\":1,\"componentType\":5126,\"count\":").append(vertices).append(",\"type\":\"VEC3\"},");
		accessors.append("{\"bufferView\":2,\"componentType\":5125,\"count\":").append(idx.length)
				.append(",\"type\":\"SCALAR\"}");
		int view = 3;
		if (vc != null) {
			views.append(",{\"buffer\":0,\"byteOffset\":").append(colorOffset).append(",\"byteLength\":").append(colorBytes)
					.append(",\"target\":34962}");
			accessors.append(",{\"bufferView\":").append(view).append(",\"componentType\":5126,\"count\":").append(vertices)
					.append(",\"type\":\"VEC3\"}");
			attributes.append(",\"COLOR_0\":").append(view);
			view++;
		}
		String texture = "";
		String extra = "";
		if (textured) {
			views.append(",{\"buffer\":0,\"byteOffset\":").append(uvOffset).append(",\"byteLength\":").append(uvBytes)
					.append(",\"target\":34962}");
			accessors.append(",{\"bufferView\":").append(view).append(",\"componentType\":5126,\"count\":").append(vertices)
					.append(",\"type\":\"VEC2\"}");
			attributes.append(",\"TEXCOORD_0\":").append(view);
			view++;
			views.append(",{\"buffer\":0,\"byteOffset\":").append(pngOffset).append(",\"byteLength\":").append(pngBytes)
					.append('}');
			texture = ",\"baseColorTexture\":{\"index\":0}";
			extra = ",\"images\":[{\"bufferView\":" + view + ",\"mimeType\":\"image/png\"}],"
					+ "\"samplers\":[{\"magFilter\":9729,\"minFilter\":9987,\"wrapS\":33071,\"wrapT\":33071}],"
					+ "\"textures\":[{\"sampler\":0,\"source\":0}]";
		}
		String json = "{\"asset\":{\"version\":\"2.0\",\"generator\":\"Bio7 " + jsonText(e.kind) + "\"},"
				+ "\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0,\"name\":\"" + jsonText(e.title) + "\"}],"
				+ "\"meshes\":[{\"name\":\"isosurface\",\"primitives\":[{\"attributes\":{" + attributes
				+ "},\"indices\":2,\"material\":0,\"mode\":4}]}],"
				+ "\"materials\":[{\"name\":\"isosurface\",\"doubleSided\":true,"
				+ (e.opacity < 1 ? "\"alphaMode\":\"BLEND\"," : "")
				+ "\"pbrMetallicRoughness\":{\"baseColorFactor\":[" + c[0] + "," + c[1] + "," + c[2] + "," + e.opacity
				+ "]" + texture + ",\"metallicFactor\":0.0,\"roughnessFactor\":0.5}}]" + extra + ","
				+ "\"buffers\":[{\"byteLength\":" + binLength + "}],"
				+ "\"bufferViews\":[" + views + "],"
				+ "\"accessors\":[" + accessors + "]}";
		byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
		/* The chunks are aligned to 4 bytes (JSON with spaces)! */
		int jsonLength = (jsonBytes.length + 3) & ~3;
		int total = 12 + 8 + jsonLength + 8 + binLength;
		ByteBuffer buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
		buffer.putInt(0x46546C67).putInt(2).putInt(total);
		buffer.putInt(jsonLength).putInt(0x4E4F534A);
		buffer.put(jsonBytes);
		for (int i = jsonBytes.length; i < jsonLength; i++) {
			buffer.put((byte) ' ');
		}
		buffer.putInt(binLength).putInt(0x004E4942);
		for (float v : p) {
			buffer.putFloat(v);
		}
		for (float v : n) {
			buffer.putFloat(v);
		}
		for (int v : idx) {
			buffer.putInt(v);
		}
		if (vc != null) {
			for (float v : vc) {
				buffer.putFloat(v);
			}
		}
		if (textured) {
			for (float v : e.texCoords) {
				buffer.putFloat(v);
			}
			buffer.put(png);
		}
		/* The padding of the binary chunk (zeros) */
		Files.write(file.toPath(), buffer.array());
	}

	private static String jsonText(String text) {
		StringBuilder sb = new StringBuilder();
		for (char ch : text.toCharArray()) {
			if (ch == '"' || ch == '\\') {
				sb.append('\\').append(ch);
			} else if (ch < 0x20) {
				sb.append(' ');
			} else {
				sb.append(ch);
			}
		}
		return sb.toString();
	}

	/**
	 * Exports the iso surface as a binary legacy VTK file (polygonal data with
	 * normals, e.g., for ParaView).
	 * 
	 * @param file the *.vtk file
	 * @throws IOException if the file can't be written
	 */
	public void exportVtk(File file) throws IOException {
		writeVtk(file, exportData());
	}

	private static void writeVtk(File file, ExportData e) throws IOException {
		float[] p = e.positions;
		float[] n = e.normals;
		int[] idx = e.indices;
		int vertices = p.length / 3;
		int triangles = idx.length / 3;
		/* The binary legacy VTK format is big endian! */
		try (DataOutputStream out = new DataOutputStream(
				new BufferedOutputStream(new FileOutputStream(file), 1 << 16))) {
			String title = ("Bio7 " + e.kind + " of " + e.title + ", unit " + e.unit).replace('\n', ' ');
			out.write(("# vtk DataFile Version 3.0\n" + (title.length() > 250 ? title.substring(0, 250) : title)
					+ "\nBINARY\nDATASET POLYDATA\nPOINTS " + vertices + " float\n").getBytes(StandardCharsets.US_ASCII));
			for (float v : p) {
				out.writeFloat(v);
			}
			out.write(("\nPOLYGONS " + triangles + " " + triangles * 4 + "\n").getBytes(StandardCharsets.US_ASCII));
			for (int i = 0; i < idx.length; i += 3) {
				out.writeInt(3);
				out.writeInt(idx[i]);
				out.writeInt(idx[i + 1]);
				out.writeInt(idx[i + 2]);
			}
			out.write(("\nPOINT_DATA " + vertices + "\nNORMALS normals float\n").getBytes(StandardCharsets.US_ASCII));
			for (float v : n) {
				out.writeFloat(v);
			}
			if (e.vertexColors != null) {
				/* Binary color scalars are unsigned chars! */
				out.write("\nCOLOR_SCALARS colors 3\n".getBytes(StandardCharsets.US_ASCII));
				for (float v : e.vertexColors) {
					out.writeByte(Math.round(v * 255));
				}
			}
			out.write('\n');
		}
	}

	/**
	 * Returns a description of the stack and the iso surface.
	 */
	public synchronized String getInfo() {
		if (meshOnly) {
			int triangles = indices != null ? indices.length / 3 : 0;
			return meshName + " (mesh): " + (meshVertices != null ? meshVertices.length / 3 : 0) + " vertices, "
					+ triangles + " triangles";
		}
		if (data == null) {
			return "No stack loaded";
		}
		String title = image != null ? image.getTitle() : "Data";
		int vertices = positions != null ? positions.length / 3 : 0;
		int triangles = indices != null ? indices.length / 3 : 0;
		return title + ": " + nx + " x " + ny + " x " + nz + " voxels, " + vertices + " vertices, " + triangles
				+ " triangles" + (activeSelection.isAll() ? "" : " (" + activeSelection + ")");
	}

	/* A snapshot of the mesh and the data for the measurements (see Measurement3d)! */
	static class MeasureData {
		float[] vertices; // voxel coordinates of the data (y = row)
		int[] triangles;
		float[] data;
		int nx, ny, nz;
		/*
		 * The position of the values in the coordinates of the vertices (a block of a
		 * pyramid, see PyramidMeasure: the vertices in voxels of the whole level), else 0
		 */
		int ox, oy, oz;
		/*
		 * The values of the stack at the vertices (one voxel inside, see
		 * Measurement3d.measureParts) if already sampled (a mesh joined from blocks,
		 * see PyramidMeasure), else null (sampled from values)
		 */
		double[] vertexValues;
		double stepX, stepY, stepZ; // the size of a data voxel in pixels (z: with the calibrated voxel depth)
		int resolution = 1; // the upsampling of the stack for the measurements (see setMeasureResolution)
		double valueOffset; // the stored data are value - valueOffset (64-bit stacks)
		/*
		 * The values of the stack (value - valuesOffset): the data or, with a
		 * selection, the values of the stack (the data is the field of the selection)
		 */
		float[] values;
		double valuesOffset;
		ValueSelection selection = ValueSelection.ALL;
		/* The removed (hidden) triangles (the surface cut open, see removeSurface) or null */
		java.util.BitSet hidden;
		int hiddenVersion = -1;

		/* A copy with other hidden triangles (e.g., the state at the start of a stroke of the eraser) */
		MeasureData withHidden(java.util.BitSet other) {
			MeasureData m = new MeasureData();
			m.vertices = vertices;
			m.triangles = triangles;
			m.data = data;
			m.nx = nx;
			m.ny = ny;
			m.nz = nz;
			m.ox = ox;
			m.oy = oy;
			m.oz = oz;
			m.stepX = stepX;
			m.stepY = stepY;
			m.stepZ = stepZ;
			m.resolution = resolution;
			m.valueOffset = valueOffset;
			m.values = values;
			m.valuesOffset = valuesOffset;
			m.selection = selection;
			m.pixelSize = pixelSize;
			m.unit = unit;
			m.isoValue = isoValue;
			m.image = image;
			m.origin = origin;
			m.hidden = other;
			m.hiddenVersion = hiddenVersion;
			return m;
		}
		double pixelSize;
		String unit;
		double isoValue;
		ImagePlus image;
		/*
		 * An imported mesh: the file coordinates of the position 0 (x, y with the y axis
		 * downwards, z) or null
		 */
		double[] origin;
		/* The measurement at the full resolution of a pyramid (see PyramidMeasure): its settings for the table, else null */
		String pyramidNote;
	}

	/*
	 * Sets the colors (RGB per vertex) of the measured objects for the mesh (the
	 * triangles) or null (the colors are removed with a new mesh)!
	 */
	synchronized void setObjectColors(float[] colors, int[] mesh) {
		objectColors = colors;
		objectColorsMesh = mesh;
		colorsDirty = true;
		upload = true;
	}

	/*
	 * Draws triangles of the mesh (the indices of the triangles) in a color on the
	 * surface (e.g., the triangles of a picked point)!
	 */
	synchronized void renderTriangles(GL2 gl, boolean cartesian, int[] mesh, int[] triangles, float[] rgb,
			boolean fill, float lineWidth) {
		renderTriangles(gl, cartesian, mesh, triangles, rgb, fill, lineWidth, 1);
	}

	/* The same, translucent (alpha < 1, e.g., a measured area on the surface)! */
	synchronized void renderTriangles(GL2 gl, boolean cartesian, int[] mesh, int[] triangles, float[] rgb,
			boolean fill, float lineWidth, float alpha) {
		renderTriangles(gl, cartesian, mesh, triangles, rgb, fill, lineWidth, alpha, false, false);
	}

	/*
	 * The same; throughSurface: without the depth test (visible through the
	 * surface, e.g., a measured cavity inside of the object); withRemoved: also the
	 * triangles removed by the eraser (a measured volume complete)
	 */
	synchronized void renderTriangles(GL2 gl, boolean cartesian, int[] mesh, int[] triangles, float[] rgb,
			boolean fill, float lineWidth, float alpha, boolean throughSurface, boolean withRemoved) {
		renderTriangles(gl, cartesian, mesh, triangles, rgb, fill, lineWidth, alpha, throughSurface, withRemoved, false);
	}

	/*
	 * The same; insideOnly: only the triangles which are seen from inside of the
	 * material (their outer side faces away from the viewer, e.g., through an
	 * opening cut into the surface): a measurement inside is not drawn on the
	 * outside
	 */
	synchronized void renderTriangles(GL2 gl, boolean cartesian, int[] mesh, int[] triangles, float[] rgb,
			boolean fill, float lineWidth, float alpha, boolean throughSurface, boolean withRemoved, boolean insideOnly) {
		if (!show || positions == null || indices == null || mesh != meshTriangles || triangles == null) {
			return;
		}
		float d = depth * zScale;
		gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_POLYGON_BIT | GL2.GL_LINE_BIT
				| GL2.GL_COLOR_BUFFER_BIT | GL2.GL_DEPTH_BUFFER_BIT);
		gl.glPushMatrix();
		if (cartesian) {
			gl.glTranslatef(-width / 2, -height / 2, -d / 2);
		}
		if (alpha < 1) {
			gl.glEnable(GL.GL_BLEND);
			gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
			gl.glDepthMask(false);
		}
		gl.glScalef(1, 1, zScale);
		gl.glDisable(GL2.GL_LIGHTING);
		gl.glDisable(GL.GL_TEXTURE_2D);
		gl.glDisable(GL2.GL_TEXTURE_3D);
		gl.glDisable(GL.GL_CULL_FACE);
		/* In front of the surface (the outlines in front of the filled triangles) */
		if (fill) {
			gl.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_FILL);
			gl.glEnable(GL.GL_POLYGON_OFFSET_FILL);
			gl.glPolygonOffset(-2, -4);
		} else {
			gl.glPolygonMode(GL.GL_FRONT_AND_BACK, GL2.GL_LINE);
			gl.glEnable(GL2.GL_POLYGON_OFFSET_LINE);
			gl.glPolygonOffset(-3, -8);
			gl.glLineWidth(lineWidth);
		}
		if (throughSurface) {
			gl.glDisable(GL.GL_DEPTH_TEST);
		}
		gl.glColor4f(rgb[0], rgb[1], rgb[2], alpha);
		/* The viewer in the coordinates of the positions: the eye (perspective) or the view direction (orthographic) */
		double[] viewer = insideOnly ? viewer(gl) : null;
		gl.glBegin(GL.GL_TRIANGLES);
		java.util.BitSet hidden = withRemoved ? null : hiddenTriangles;
		for (int t : triangles) {
			if (hidden != null && hidden.get(t)) {
				continue;
			}
			if (viewer != null && !seenFromInside(t, viewer)) {
				continue;
			}
			for (int k = 0; k < 3; k++) {
				int v = indices[t * 3 + k] * 3;
				gl.glVertex3f(positions[v], positions[v + 1], positions[v + 2]);
			}
		}
		gl.glEnd();
		gl.glPopMatrix();
		gl.glPopAttrib();
	}

	synchronized MeasureData getMeasureData() {
		if (data == null && !meshOnly) {
			return null;
		}
		MeasureData m = new MeasureData();
		m.vertices = meshVertices;
		m.triangles = meshTriangles;
		m.data = data;
		m.values = rawData != null ? rawData : data;
		m.valuesOffset = valueOffset;
		m.selection = activeSelection;
		m.nx = nx;
		m.ny = ny;
		m.nz = nz;
		m.stepX = stepX;
		m.stepY = stepY;
		m.stepZ = stepZ;
		m.pixelSize = pixelSize;
		m.unit = unit;
		/* With a selection the data is the field of the selection (its iso value) */
		boolean all = activeSelection.isAll();
		m.isoValue = all ? isoValue : activeSelection.isoLevel();
		m.valueOffset = all ? valueOffset : 0;
		m.hidden = hiddenTriangles;
		m.hiddenVersion = removedVersion;
		m.image = image;
		m.origin = meshOnly ? meshOrigin.clone() : null;
		return m;
	}

	/* The settings of the surface of a loaded stack for the measurements at the full resolution of a pyramid (see PyramidMeasure) */
	static final class Settings {
		ImagePlus image;
		double isoValue; // in the units of the image
		float fieldIso; // the iso value of the field (value - offset or the iso level of the selection)
		float smoothing; // voxels
		int iterations; // mesh smoothing
		ValueSelection selection;
		double valueOffset;
		double voxelDepth; // the depth of a voxel of the image relative to its width
		double pixelSize;
		String unit;
	}

	/* The settings or null if no stack is loaded (an imported mesh, the data of a model) */
	synchronized Settings settings() {
		if (data == null || meshOnly || image == null) {
			return null;
		}
		Settings s = new Settings();
		s.image = image;
		boolean all = activeSelection.isAll();
		s.isoValue = all ? isoValue : activeSelection.isoLevel();
		s.fieldIso = (float) meshIso();
		s.smoothing = smoothing;
		s.iterations = meshSmoothing;
		s.selection = activeSelection;
		s.valueOffset = valueOffset;
		s.voxelDepth = voxelDepth;
		s.pixelSize = pixelSize;
		s.unit = unit;
		return s;
	}

	/** Returns the size of the (reduced) data (width, height, depth) or null. */
	public synchronized int[] getDataSize() {
		return data != null || meshOnly ? new int[] { nx, ny, nz } : null;
	}

	/**
	 * Displays an imported mesh (e.g., of the Model tab, see MeshModel) instead of
	 * the iso surface of a stack. The mesh can be measured (see Measurement3d),
	 * clipped, colored and exported like an iso surface (without the functions of
	 * the voxels, e.g., the region statistics).
	 *
	 * @param mesh  the mesh (duplicate vertices merged, see MeshData.weld)
	 * @param scale the size of a unit of the file in the unit (e.g., 0.001 for a
	 *              file in mm and the unit m)
	 * @param unit  the unit of the measurements
	 */
	public void setMesh(com.eco.bio7.loader3d.MeshData mesh, double scale, String unit) {
		float[] b = mesh.getBounds();
		float extent = Math.max(b[3] - b[0], Math.max(b[4] - b[1], b[5] - b[2]));
		/* The display: the largest dimension 512 pixels (s units of the file per pixel) */
		float s = extent > 0 ? extent / 512f : 1;
		int w = Math.max(1, (int) Math.ceil((b[3] - b[0]) / s));
		int h = Math.max(1, (int) Math.ceil((b[4] - b[1]) / s));
		int d = Math.max(1, (int) Math.ceil((b[5] - b[2]) / s));
		/* Like a stack: the first row at the top (y downwards) */
		float[] p = mesh.positions;
		float[] v = new float[p.length];
		for (int i = 0; i < p.length; i += 3) {
			v[i] = (p[i] - b[0]) / s - 0.5f;
			v[i + 1] = (b[4] - p[i + 1]) / s - 0.5f;
			v[i + 2] = (p[i + 2] - b[2]) / s - 0.5f;
		}
		/* The mirrored y axis reverses the orientation of the triangles */
		int[] t = mesh.triangles.clone();
		for (int i = 0; i < t.length; i += 3) {
			int tmp = t[i + 1];
			t[i + 1] = t[i + 2];
			t[i + 2] = tmp;
		}
		synchronized (this) {
			data = null;
			smoothSource = null;
			smoothField = null;
			valueOffset = 0;
			colorOffset = 0;
			image = null;
			fullData = null;
			fullKey = null;
			fullPrepareKey = null;
			fullSmoothField = null;
			meshOnly = true;
			resetRemoved();
			meshName = mesh.name;
			meshFileColors = mesh.colors;
			meshOrigin = new double[] { b[0] * scale, b[4] * scale, b[2] * scale };
			nx = w;
			ny = h;
			nz = d;
			stepX = 1;
			stepY = 1;
			stepZ = 1;
			voxelDepth = 1;
			width = w;
			height = h;
			depth = d;
			pixelSize = s * scale;
			this.unit = unit != null ? unit : "unit";
			displayMin = 0;
			displayMax = 1;
			lut = null;
			colorData = null;
			imageColors = null;
			customColorData = false;
			objectColors = null;
			objectColorsMesh = null;
			/* The colors of the file */
			colorMode = mesh.colors != null ? COLOR_IMAGE : COLOR_SINGLE;
			meshVertices = v;
			meshTriangles = t;
			bake(HeightMaps.isFlipVertically());
			colorsDirty = true;
			upload = true;
		}
		notifyListener();
	}

	/** Returns true if an imported mesh is displayed (see setMesh). */
	public synchronized boolean isMesh() {
		return meshOnly;
	}

	/** Returns the loaded ImageJ image (null for the data of a model). */
	public synchronized ImagePlus getImage() {
		return image;
	}

	public synchronized float getWidth() {
		return width;
	}

	public synchronized float getHeight() {
		return height;
	}

	/**
	 * Returns the depth (the slices multiplied with the calibrated voxel depth and
	 * the z scale).
	 */
	public synchronized float getDepth() {
		return depth * zScale;
	}

	public synchronized double getDisplayMin() {
		return displayMin;
	}

	public synchronized double getDisplayMax() {
		return displayMax;
	}

	/**
	 * Sets the values of the stack for the iso surface (used by the next load, a
	 * loaded stack is loaded again): ValueSelection.ALL (the iso surface of the
	 * iso value, the default), ValueSelection.IMAGE_THRESHOLD (the values in the
	 * threshold of the image in ImageJ, e.g., only the particles), a range of
	 * values (ValueSelection.range) or the labels of a segmentation
	 * (ValueSelection.labels). With a selection the iso value is not used.
	 *
	 * @param selection the selection (null = all values)
	 */
	public void setSelection(ValueSelection selection) {
		boolean loaded;
		synchronized (this) {
			this.selection = selection != null ? selection : ValueSelection.ALL;
			loaded = image != null && data != null;
		}
		if (loaded) {
			reload();
		}
	}

	/** Returns the selection of the values (see setSelection). */
	public synchronized ValueSelection getSelection() {
		return selection;
	}

	/**
	 * Returns the selection of the loaded stack (e.g., the range of the threshold
	 * of the image) or ValueSelection.ALL.
	 */
	public synchronized ValueSelection getActiveSelection() {
		return activeSelection;
	}

	/* The iso value of the mesh in the stored data: the iso value or the level of the field of a selection */
	private double meshIso() {
		return activeSelection.isAll() ? isoValue - valueOffset : activeSelection.isoLevel();
	}

	public synchronized double getIsoValue() {
		return isoValue;
	}

	/**
	 * Sets the iso value (in the units of the image) and computes the surface
	 * again.
	 */
	public void setIsoValue(double isoValue) {
		synchronized (this) {
			this.isoValue = isoValue;
			isoExplicit = true;
		}
		update();
	}

	public float getSmoothing() {
		return smoothing;
	}

	/**
	 * The sigma (voxels of the stack) of the Gaussian smoothing of the stack (0 =
	 * off, the default). The measurements use the same smoothing.
	 */
	public void setSmoothing(float smoothing) {
		synchronized (this) {
			this.smoothing = Math.max(0, smoothing);
		}
		update();
	}

	public int getMeshSmoothing() {
		return meshSmoothing;
	}

	/**
	 * The number of Taubin smoothing iterations of the mesh (0 = off).
	 */
	public void setMeshSmoothing(int iterations) {
		synchronized (this) {
			this.meshSmoothing = Math.max(0, iterations);
		}
		update();
	}

	public int getMaxSize() {
		return maxSize;
	}

	/**
	 * The maximum number of voxels of a dimension (applied when a stack is
	 * loaded).
	 */
	public void setMaxSize(int maxSize) {
		this.maxSize = Math.max(8, maxSize);
	}

	public float getZScale() {
		return zScale;
	}

	public void setZScale(float zScale) {
		synchronized (this) {
			this.zScale = Math.max(0.01f, zScale);
		}
		clippingChanged(); // the cut planes depend on the z scale
	}

	public float getOpacity() {
		return opacity;
	}

	public synchronized void setOpacity(float opacity) {
		this.opacity = Math.max(0.05f, Math.min(1, opacity));
		/* The opacity is part of the vertex colors! */
		if (vertexColors != null) {
			upload = true;
		}
	}

	public boolean isShow() {
		return show;
	}

	public void setShow(boolean show) {
		this.show = show;
	}

	public boolean isHeadLight() {
		return headLight;
	}

	/**
	 * A light from the viewer (else the lights of the scene).
	 */
	public void setHeadLight(boolean headLight) {
		this.headLight = headLight;
	}

	/**
	 * Returns true if the triangles of the surface are drawn as lines over the
	 * surface.
	 * 
	 * @return true if the wireframe is shown
	 */
	public boolean isWireframe() {
		return wireframe;
	}

	/**
	 * Shows the triangles of the surface as lines over the surface (e.g., to see
	 * the resolution of the mesh).
	 * 
	 * @param wireframe true to show the wireframe
	 */
	public void setWireframe(boolean wireframe) {
		this.wireframe = wireframe;
	}

	/**
	 * Sets the color of the wireframe (r, g, b from 0 to 1).
	 * 
	 * @param rgb the color
	 */
	public void setWireframeColor(float[] rgb) {
		this.wireframeColor = rgb.clone();
	}

	public boolean isLutColor() {
		return lutColor;
	}

	/**
	 * Use the color of the LUT at the iso value (else the selected color).
	 */
	public void setLutColor(boolean lutColor) {
		this.lutColor = lutColor;
	}

	public synchronized int getColorMode() {
		return colorMode;
	}

	/**
	 * Selects the colors of the surface: COLOR_SINGLE (the selected color or the
	 * LUT color at the iso value), COLOR_INTENSITY (the intensity of the stack or
	 * of the color channel one voxel inside of the surface, with the LUT) or
	 * COLOR_DEPTH (the z position, with the LUT or Viridis for a gray LUT) or
	 * COLOR_IMAGE (the displayed colors of the image, e.g., of an RGB stack).
	 */
	public synchronized void setColorMode(int mode) {
		this.colorMode = mode;
		colorsDirty = true;
	}

	public synchronized int getColorChannel() {
		return colorChannel;
	}

	/**
	 * The channel of a multichannel stack for the intensity colors (0 = the
	 * channel of the surface). The stack is loaded again!
	 */
	public void setColorChannel(int channel) {
		synchronized (this) {
			this.colorChannel = Math.max(0, channel);
		}
		reload();
	}

	public void setColor(float r, float g, float b) {
		this.color = new float[] { r, g, b };
	}

	public float[] getColor() {
		return color.clone();
	}

	/**
	 * A listener which is called (in a background thread) when the surface has
	 * been computed.
	 */
	public void setUpdateListener(Runnable listener) {
		this.updateListener = listener;
	}

	/* Growable primitive lists! */
	static class FloatList {
		private float[] a = new float[3 * 1024];
		private int size;

		void add(float x, float y, float z) {
			if (size + 3 > a.length) {
				a = Arrays.copyOf(a, a.length * 2);
			}
			a[size++] = x;
			a[size++] = y;
			a[size++] = z;
		}

		float get(int i) {
			return a[i];
		}

		float[] toArray() {
			return Arrays.copyOf(a, size);
		}
	}

	static class IntList {
		private int[] a = new int[3 * 1024];
		private int size;

		void add(int x, int y, int z) {
			if (size + 3 > a.length) {
				a = Arrays.copyOf(a, a.length * 2);
			}
			a[size++] = x;
			a[size++] = y;
			a[size++] = z;
		}

		void add(int x) {
			if (size + 1 > a.length) {
				a = Arrays.copyOf(a, a.length * 2);
			}
			a[size++] = x;
		}

		int get(int i) {
			return a[i];
		}

		int size() {
			return size;
		}

		int[] toArray() {
			return Arrays.copyOf(a, size);
		}
	}
}
