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

import java.nio.file.Path;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalBand;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.process.ImageProcessor;

/**
 * The elevation of a terrain model (DEM) at points in the map coordinates of
 * another coordinate system: bilinear between the pixel centres, NaN outside of
 * the model and at no data.
 */
final class GeoElevation implements AutoCloseable {

	/* The values of a window of the model (row by row), its geotransform (of the window) and its size */
	private final float[] values;
	private final int w, h;
	private final double[] inv;
	private final double noData;
	private final CoordinateTransform ct;

	private GeoElevation(float[] values, int w, int h, double[] gt, double noData, CoordinateTransform ct) {
		this.values = values;
		this.w = w;
		this.h = h;
		this.inv = invert(gt);
		this.noData = noData;
		this.ct = ct;
	}

	/** True for an image usable as terrain model: georeferenced, one channel, not RGB. */
	static boolean isModel(ImagePlus imp) {
		return imp != null && imp.getBitDepth() != 24 && imp.getNChannels() == 1 && GdalExport.geoTransform(imp) != null;
	}

	/**
	 * The model of an open image (its current slice, the calibrated values);
	 * wkt: the coordinate system of the points (null: the one of the model).
	 */
	static GeoElevation of(ImagePlus dem, String wkt) {
		double[] gt = GdalExport.geoTransform(dem);
		if (gt == null) {
			throw new GdalException(dem.getTitle() + " is not georeferenced");
		}
		ImageProcessor ip = dem.getProcessor();
		int w = ip.getWidth(), h = ip.getHeight();
		float[] v = new float[w * h];
		for (int i = 0; i < v.length; i++) {
			v[i] = ip.getPixelValue(i % w, i / w);
		}
		double nd = Double.NaN;
		Object ndv = dem.getProperty(GdalImageJ.NODATA);
		if (ndv != null) {
			try {
				nd = Double.parseDouble(String.valueOf(ndv));
			} catch (NumberFormatException e) {
				nd = Double.NaN;
			}
		}
		return new GeoElevation(v, w, h, gt, nd, transform(wkt, GdalExport.projection(dem)));
	}

	/**
	 * The model of a raster file (its first band, only the window around the
	 * extent {minX, minY, maxX, maxY} in the coordinates of wkt).
	 */
	static GeoElevation of(Path file, String wkt, double[] extent) {
		try (GdalDataset ds = Gdal.open(file.toString())) {
			double[] gt = ds.geoTransform();
			if (gt == null || ds.bandCount() < 1) {
				throw new GdalException(file.getFileName() + " is not a georeferenced raster");
			}
			CoordinateTransform ct = transform(wkt, ds.projection());
			/* The window: the corners and edges of the extent in the pixels of the model */
			double[] inv = invert(gt);
			double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
			for (int i = 0; i <= 8; i++) {
				for (int j = 0; j <= 8; j++) {
					double x = extent[0] + (extent[2] - extent[0]) * i / 8, y = extent[1] + (extent[3] - extent[1]) * j / 8;
					double[] p = ct == null ? new double[] { x, y } : ct.transform(x, y);
					double px = inv[0] + inv[1] * p[0] + inv[2] * p[1], py = inv[3] + inv[4] * p[0] + inv[5] * p[1];
					x0 = Math.min(x0, px);
					y0 = Math.min(y0, py);
					x1 = Math.max(x1, px);
					y1 = Math.max(y1, py);
				}
			}
			int wx0 = (int) Math.max(0, Math.floor(x0) - 2), wy0 = (int) Math.max(0, Math.floor(y0) - 2);
			int wx1 = (int) Math.min(ds.width(), Math.ceil(x1) + 2), wy1 = (int) Math.min(ds.height(), Math.ceil(y1) + 2);
			if (wx1 <= wx0 || wy1 <= wy0) {
				if (ct != null) {
					ct.close();
				}
				throw new GdalException("The ROIs are outside of the terrain model " + file.getFileName());
			}
			if ((long) (wx1 - wx0) * (wy1 - wy0) > 200_000_000L) {
				if (ct != null) {
					ct.close();
				}
				throw new GdalException("The area of the ROIs is too large in the terrain model " + file.getFileName() + " (more than 200 million pixels)");
			}
			GdalBand b = ds.band(1);
			float[] v = b.readFloats(wx0, wy0, wx1 - wx0, wy1 - wy0);
			Double nd = b.noData();
			double scale = b.scale(), offset = b.offset();
			if (scale != 1 || offset != 0) {
				for (int i = 0; i < v.length; i++) {
					if (nd == null || v[i] != nd.floatValue()) {
						v[i] = (float) (v[i] * scale + offset);
					} else {
						v[i] = Float.NaN;
					}
				}
				nd = null;
			}
			double[] wgt = { gt[0] + wx0 * gt[1] + wy0 * gt[2], gt[1], gt[2], gt[3] + wx0 * gt[4] + wy0 * gt[5], gt[4], gt[5] };
			return new GeoElevation(v, wx1 - wx0, wy1 - wy0, wgt, nd == null ? Double.NaN : nd, ct);
		}
	}

	/** The elevation at a point (map coordinates of the points), NaN outside or at no data. */
	double at(double x, double y) {
		double[] p = ct == null ? new double[] { x, y } : ct.transform(x, y);
		/* The pixel coordinates relative to the pixel centres */
		double px = inv[0] + inv[1] * p[0] + inv[2] * p[1] - 0.5, py = inv[3] + inv[4] * p[0] + inv[5] * p[1] - 0.5;
		if (px < -0.5 || py < -0.5 || px > w - 0.5 || py > h - 0.5) {
			return Double.NaN;
		}
		int ix = (int) Math.floor(px), iy = (int) Math.floor(py);
		double fx = px - ix, fy = py - iy, sum = 0, weights = 0;
		for (int j = 0; j <= 1; j++) {
			for (int i = 0; i <= 1; i++) {
				int cx = Math.max(0, Math.min(w - 1, ix + i)), cy = Math.max(0, Math.min(h - 1, iy + j));
				double v = values[cy * w + cx];
				if (Double.isNaN(v) || v == noData) {
					continue;
				}
				double weight = (i == 0 ? 1 - fx : fx) * (j == 0 ? 1 - fy : fy);
				sum += v * weight;
				weights += weight;
			}
		}
		/* At no data next to valid pixels: the mean of the valid ones */
		return weights > 1e-9 ? sum / weights : Double.NaN;
	}

	@Override
	public void close() {
		if (ct != null) {
			ct.close();
		}
	}

	/* From the coordinates of the points to the ones of the model (null: the same or unknown) */
	private static CoordinateTransform transform(String from, String to) {
		if (from == null || to == null || from.equals(to) || from.isBlank() || to.isBlank()) {
			return null;
		}
		try (SpatialReference a = SpatialReference.fromWkt(from); SpatialReference b = SpatialReference.fromWkt(to)) {
			return a.transformTo(b);
		}
	}

	/* The inverse geotransform: map coordinates to pixels */
	private static double[] invert(double[] gt) {
		double det = gt[1] * gt[5] - gt[2] * gt[4];
		if (det == 0) {
			throw new GdalException("The geotransform of the terrain model is not invertible");
		}
		double a = gt[5] / det, b = -gt[2] / det, d = -gt[4] / det, e = gt[1] / det;
		return new double[] { -a * gt[0] - b * gt[3], a, b, -d * gt[0] - e * gt[3], d, e };
	}
}
