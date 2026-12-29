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
package com.eco.bio7.image.r;

import java.util.LinkedHashMap;
import java.util.Map;

import com.eco.bio7.image.ImageArrays;
import com.eco.bio7.rbridge.backend.RBackend;
import com.eco.bio7.rffm.RException;
import com.eco.bio7.rffm.RValue;

import ij.ImagePlus;

/**
 * Stacks and hyperstacks to and from R as one array (all planes in one
 * transfer): dim c(width, height, channels, slices, frames), a stack c(width,
 * height, slices); RGB with 3 after the height.
 */
public final class ImageArrayR {

	private ImageArrayR() {
	}

	/**
	 * The image (all planes) as array name in R in the transfer type (0 double, 1
	 * integer, 2 byte (raw), 3 RGB byte (raw)), with imageSizeX, imageSizeY and
	 * imageInfo (dimensions, calibration, title). Returns the dimensions.
	 */
	public static int[] toR(RBackend c, ImagePlus imp, int type, String name) throws RException {
		ImageArrays.Planes p = ImageArrays.planes(imp, type, true);
		int[] dim = ImageArrays.rDim(p);
		RValue v = switch (p.data()) {
		case double[] d -> RValue.of(d);
		case int[] i -> RValue.of(i);
		case byte[] b -> RValue.of(b);
		default -> throw new IllegalStateException();
		};
		c.assign(name, v.withDim(dim));
		c.assign("imageSizeX", new int[] { imp.getWidth() });
		c.assign("imageSizeY", new int[] { imp.getHeight() });
		Map<String, RValue> info = new LinkedHashMap<>();
		for (Map.Entry<String, Object> e : ImageArrays.info(imp).entrySet()) {
			info.put(e.getKey(), switch (e.getValue()) {
			case Integer i -> RValue.of(i.intValue());
			case Double d -> RValue.of(d.doubleValue());
			default -> RValue.of(String.valueOf(e.getValue()));
			});
		}
		c.assign("imageInfo", RValue.listOf(info));
		return dim;
	}

	/**
	 * Whether the R object name is an array with more than two dimensions or a
	 * list of matrices (a stack for fromR).
	 */
	public static boolean isStack(RBackend c, String name) throws RException {
		RValue v = c.eval("try(local({ x <- " + name + "; (is.array(x) && length(dim(x)) > 2) || (is.list(x) && !is.data.frame(x) && length(x) > 0 && (is.matrix(x[[1]]) || is.array(x[[1]]) || is.numeric(x[[1]]) || is.raw(x[[1]]))) }), silent = TRUE)");
		return v instanceof RValue.Logical l && l.length() == 1 && l.asBooleans()[0];
	}

	/**
	 * An image of an array or a list of matrices in R: dim c(width, height,
	 * [channels,] slices[, frames]) (as toR); a list: one plane per element
	 * (matrices of width x height, vectors with imageSizeX and imageSizeY, the RGB
	 * matrices of the transfer (pixels, 3)). type: 0 RGB (3 after the height), 1
	 * 8-bit, 2 32-bit, 3 16-bit, 4 64-bit.
	 */
	public static ImagePlus fromR(RBackend c, String name, int type) throws RException {
		boolean rgb = type == 0;
		c.voidEval(".bio7ImageArray <- try(local({ x <- " + name + "\n" //
				+ "  if (is.list(x) && !is.data.frame(x)) {\n" //
				+ "    d <- dim(x[[1]])\n" //
				+ "    if (is.null(d)) d <- c(imageSizeX, imageSizeY)\n" //
				+ "    else if (length(d) == 2 && d[2] == 3 && " + rgb + " && exists('imageSizeX') && d[1] == imageSizeX * imageSizeY) d <- c(imageSizeX, imageSizeY, 3)\n" //
				+ "    x <- array(unlist(x), c(d, length(x)))\n" //
				+ "  }\n" //
				+ "  x }), silent = TRUE)");
		try {
			RValue err = c.eval("inherits(.bio7ImageArray, 'try-error')");
			if (err.booleans()[0]) {
				String msg = c.eval("as.character(.bio7ImageArray)").strings()[0].trim();
				throw new IllegalArgumentException(name + ": " + msg);
			}
			RValue v = c.eval(".bio7ImageArray");
			int[] d = v.dim();
			if (d == null || d.length < 2) {
				throw new IllegalArgumentException(name + " is not an array with dimensions (width, height, ...)");
			}
			int w = d[0], h = d[1];
			int skip = 2;
			if (rgb) {
				if (d.length < 3 || d[2] != 3) {
					throw new IllegalArgumentException("A colour image needs an array c(width, height, 3, ...): " + name + " has dim c(" + join(d) + ")");
				}
				skip = 3;
			}
			int[] rest = java.util.Arrays.copyOfRange(d, skip, d.length);
			int[] czt = ImageArrays.czt(rest);
			int bitDepth = switch (type) {
			case 0 -> 24;
			case 1 -> 8;
			case 3 -> 16;
			case 4 -> 64;
			default -> 32;
			};
			java.util.function.IntToDoubleFunction values;
			if (v instanceof RValue.Raw r) {
				byte[] b = r.values();
				values = i -> b[i] & 0xff;
			} else if (v instanceof RValue.Int || v instanceof RValue.Logical) {
				int[] iv = v.ints();
				values = i -> iv[i] == RValue.NA_INTEGER ? Double.NaN : iv[i];
			} else {
				double[] dv = v.doubles();
				values = i -> dv[i];
			}
			return ImageArrays.image(name, w, h, czt[0], czt[1], czt[2], bitDepth, true, values);
		} finally {
			c.voidEval("try(rm(.bio7ImageArray), silent = TRUE)");
		}
	}

	private static String join(int[] d) {
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < d.length; i++) {
			s.append(i > 0 ? ", " : "").append(d[i]);
		}
		return s.toString();
	}
}
