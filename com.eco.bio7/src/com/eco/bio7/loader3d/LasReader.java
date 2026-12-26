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
package com.eco.bio7.loader3d;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;

/**
 * A reader of LiDAR point clouds in the LAS format (ASPRS LAS 1.0 to 1.4, the
 * point formats 0 to 10), written after the public LAS specification. Compressed
 * files (LAZ) are recognized but not read (convert them to LAS first, e.g., with
 * the R package lidR or the laszip tool).
 *
 * The coordinates are read relative to the center of the bounding box of the
 * header (float precision in the units of the file, also for large projected
 * coordinates). Large files can be thinned while reading (every n-th point).
 */
public class LasReader {

	/** The progress of the reading (see read). */
	public interface Progress {
		/**
		 * Called after a part of the points.
		 *
		 * @param done  the read points
		 * @param total all points of the file
		 * @return false to cancel the reading
		 */
		boolean update(long done, long total);
	}

	/** The header of a LAS file. */
	public static class Header {
		public int versionMajor, versionMinor;
		public int pointFormat;
		public int recordLength;
		public long pointOffset;
		public long pointCount;
		public double scaleX, scaleY, scaleZ;
		public double offsetX, offsetY, offsetZ;
		public double minX, maxX, minY, maxY, minZ, maxZ;
		public String software = "";
		public boolean compressed;

		/** Returns true if the points have colors (RGB). */
		public boolean hasRgb() {
			return pointFormat == 2 || pointFormat == 3 || pointFormat == 5 || pointFormat == 7 || pointFormat == 8
					|| pointFormat == 10;
		}

		/** Returns the version, e.g., "1.4". */
		public String getVersion() {
			return versionMajor + "." + versionMinor;
		}
	}

	private static final int CHUNK = 1 << 23;

	private LasReader() {
	}

	/** Returns true if the file has the extension *.las or *.laz. */
	public static boolean isSupported(File file) {
		String name = file.getName().toLowerCase();
		return name.endsWith(".las") || name.endsWith(".laz");
	}

	/**
	 * Reads the header of a LAS file.
	 *
	 * @param file the file
	 * @return the header
	 * @throws IOException if the file is not a LAS file or can't be read
	 */
	public static Header readHeader(File file) throws IOException {
		try (FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)) {
			return readHeader(channel, file);
		}
	}

	private static Header readHeader(FileChannel channel, File file) throws IOException {
		ByteBuffer b = ByteBuffer.allocate(375).order(ByteOrder.LITTLE_ENDIAN);
		while (b.hasRemaining() && channel.read(b) > 0) {
		}
		b.flip();
		if (b.limit() < 227 || b.get(0) != 'L' || b.get(1) != 'A' || b.get(2) != 'S' || b.get(3) != 'F') {
			throw new IOException("Not a LAS file: " + file.getName());
		}
		Header h = new Header();
		h.versionMajor = b.get(24) & 0xFF;
		h.versionMinor = b.get(25) & 0xFF;
		h.software = text(b, 58, 32);
		int headerSize = b.getShort(94) & 0xFFFF;
		h.pointOffset = b.getInt(96) & 0xFFFFFFFFL;
		int format = b.get(104) & 0xFF;
		/* LAZ: the bits 7 and 6 of the format are set */
		h.compressed = (format & 0xC0) != 0;
		h.pointFormat = format & 0x3F;
		h.recordLength = b.getShort(105) & 0xFFFF;
		h.pointCount = b.getInt(107) & 0xFFFFFFFFL;
		h.scaleX = b.getDouble(131);
		h.scaleY = b.getDouble(139);
		h.scaleZ = b.getDouble(147);
		h.offsetX = b.getDouble(155);
		h.offsetY = b.getDouble(163);
		h.offsetZ = b.getDouble(171);
		h.maxX = b.getDouble(179);
		h.minX = b.getDouble(187);
		h.maxY = b.getDouble(195);
		h.minY = b.getDouble(203);
		h.maxZ = b.getDouble(211);
		h.minZ = b.getDouble(219);
		/* LAS 1.4: the number of points with 64 bit (the legacy number is 0 for the new formats) */
		if (h.versionMajor == 1 && h.versionMinor >= 4 && headerSize >= 375 && b.limit() >= 255) {
			long count = b.getLong(247);
			if (count > 0) {
				h.pointCount = count;
			}
		}
		if (h.pointFormat > 10) {
			throw new IOException("Unknown point format " + h.pointFormat + " (LAS " + h.getVersion() + ")");
		}
		if (h.recordLength < minRecordLength(h.pointFormat)) {
			throw new IOException("The point records are too short (" + h.recordLength + " bytes for the format "
					+ h.pointFormat + ")");
		}
		return h;
	}

	private static String text(ByteBuffer b, int start, int length) {
		byte[] bytes = new byte[length];
		for (int i = 0; i < length; i++) {
			bytes[i] = b.get(start + i);
		}
		return new String(bytes, StandardCharsets.US_ASCII).replace('\0', ' ').trim();
	}

	/* The bytes of the fields of a point format (without extra bytes) */
	private static int minRecordLength(int format) {
		return switch (format) {
		case 0 -> 20;
		case 1 -> 28;
		case 2 -> 26;
		case 3 -> 34;
		case 4 -> 57;
		case 5 -> 63;
		case 6 -> 30;
		case 7 -> 36;
		case 8 -> 38;
		case 9 -> 59;
		default -> 67;
		};
	}

	/* The position of the RGB values in a record (-1 without colors) */
	private static int rgbOffset(int format) {
		return switch (format) {
		case 2 -> 20;
		case 3, 5 -> 28;
		case 7, 8, 10 -> 30;
		default -> -1;
		};
	}

	/**
	 * Reads the points of a LAS file.
	 *
	 * @param file      the file
	 * @param maxPoints the maximum number of points (more points are thinned:
	 *                  every n-th point is read), 0 for all points
	 * @param progress  the progress (can be null)
	 * @return the points or null if the reading was cancelled
	 * @throws IOException if the file can't be read (e.g., a LAZ file)
	 */
	public static LasData read(File file, long maxPoints, Progress progress) throws IOException {
		Header h = readHeader(file);
		long total = pointsInFile(file, h);
		long limit = maxPoints > 0 ? Math.min(maxPoints, Integer.MAX_VALUE / 3) : Integer.MAX_VALUE / 3;
		long step = Math.max(1, (total + limit - 1) / limit);
		int n = (int) ((total + step - 1) / step);
		LasData data = new LasData(file, h, n, step, h.hasRgb());
		/* The coordinates relative to the center (float precision) */
		double cx = (h.minX + h.maxX) / 2, cy = (h.minY + h.maxY) / 2, cz = (h.minZ + h.maxZ) / 2;
		data.centerX = cx;
		data.centerY = cy;
		data.centerZ = cz;
		float[] b = { Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE };
		int[] k = { 0 }, maxRgb = { 0 };
		/* The progress: the reading, then the octree (a fifth of the reading) */
		long work = Math.max(1, total / 5);
		Progress reading = progress == null ? null : (done1, total1) -> progress.update(done1, total1 + work);
		boolean done = scan(file, step, (x, y, z, intensity, classification, returnNumber, returns, r, g, bl) -> {
			int i = k[0];
			if (i >= n) {
				return;
			}
			float fx = (float) (x - cx), fy = (float) (y - cy), fz = (float) (z - cz);
			data.xyz[i * 3] = fx;
			data.xyz[i * 3 + 1] = fy;
			data.xyz[i * 3 + 2] = fz;
			if (fx < b[0])
				b[0] = fx;
			if (fx > b[1])
				b[1] = fx;
			if (fy < b[2])
				b[2] = fy;
			if (fy > b[3])
				b[3] = fy;
			if (fz < b[4])
				b[4] = fz;
			if (fz > b[5])
				b[5] = fz;
			data.intensity[i] = (short) intensity;
			data.classification[i] = (byte) classification;
			data.returnNumber[i] = (byte) returnNumber;
			if (data.rgb != null) {
				data.rgb[i * 3] = (short) r;
				data.rgb[i * 3 + 1] = (short) g;
				data.rgb[i * 3 + 2] = (short) bl;
				maxRgb[0] = Math.max(maxRgb[0], Math.max(r, Math.max(g, bl)));
			}
			k[0] = i + 1;
		}, reading);
		if (!done) {
			return null;
		}
		data.count = k[0];
		data.bounds = b;
		/* Some files store 8 bit colors in the 16 bit values */
		data.rgb8 = maxRgb[0] <= 255;
		data.countClasses();
		data.computeDisplayBounds();
		/* The octree for the level of detail (the last part of the progress) */
		data.octree = PointCloudOctree.build(data, progress == null ? null
				: (done2, total2) -> progress.update(total + work * done2 / Math.max(1, total2), total + work));
		return data.octree == null ? null : data;
	}

	/** A point of the file (see scan). */
	public interface PointVisitor {
		/**
		 * @param x, y, z        the coordinates of the file (scaled, with the offset)
		 * @param intensity      the intensity (unsigned 16 bit)
		 * @param classification the class
		 * @param returnNumber   the return number (1: first return)
		 * @param returns        the number of returns of the pulse
		 * @param r, g, b        the colors (unsigned 16 bit, 0 without colors)
		 */
		void point(double x, double y, double z, int intensity, int classification, int returnNumber, int returns,
				int r, int g, int b);
	}

	/* The number of the points which are in the file (also if the header has more) */
	private static long pointsInFile(File file, Header h) throws IOException {
		if (h.compressed || file.getName().toLowerCase().endsWith(".laz")) {
			throw new IOException("LAZ (compressed LAS) is read with R (rlas) or Python (laspy): use \"Load with R\" or \"Load with Python\", or convert the file to LAS (e.g., laszip -i file.laz -o file.las)");
		}
		long available = (file.length() - h.pointOffset) / h.recordLength;
		long total = Math.min(h.pointCount, Math.max(0, available));
		if (total <= 0) {
			throw new IOException("The file has no points");
		}
		return total;
	}

	/**
	 * Reads every step-th point of a LAS file without keeping the points (e.g.,
	 * for a raster of a file larger than the memory).
	 *
	 * @param file     the file
	 * @param step     every step-th point (1: all points)
	 * @param visitor  gets the points
	 * @param progress the progress (can be null)
	 * @return false if the reading was canceled
	 * @throws IOException if the file can't be read (e.g., a LAZ file)
	 */
	public static boolean scan(File file, long step, PointVisitor visitor, Progress progress) throws IOException {
		try (FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)) {
			Header h = readHeader(channel, file);
			long total = pointsInFile(file, h);
			step = Math.max(1, step);
			boolean newFormat = h.pointFormat >= 6;
			int rgbOffset = rgbOffset(h.pointFormat);
			int record = h.recordLength;
			/* Whole records per chunk */
			int perChunk = Math.max(1, CHUNK / record);
			ByteBuffer buffer = ByteBuffer.allocateDirect(perChunk * record).order(ByteOrder.LITTLE_ENDIAN);
			long position = h.pointOffset;
			long index = 0;
			while (index < total) {
				buffer.clear();
				long left = (total - index) * record;
				if (left < buffer.capacity()) {
					buffer.limit((int) left);
				}
				while (buffer.hasRemaining()) {
					int r = channel.read(buffer, position + buffer.position());
					if (r < 0) {
						break;
					}
				}
				int records = buffer.position() / record;
				if (records == 0) {
					break;
				}
				position += (long) records * record;
				/* The first record of this chunk which is read (every step-th point of the file) */
				long first = (index % step == 0) ? 0 : step - index % step;
				for (long rec = first; rec < records; rec += step) {
					int o = (int) (rec * record);
					double x = buffer.getInt(o) * h.scaleX + h.offsetX;
					double y = buffer.getInt(o + 4) * h.scaleY + h.offsetY;
					double z = buffer.getInt(o + 8) * h.scaleZ + h.offsetZ;
					int intensity = buffer.getShort(o + 12) & 0xFFFF;
					int flags = buffer.get(o + 14) & 0xFF;
					int returnNumber, returns, classification;
					if (newFormat) {
						returnNumber = flags & 0x0F;
						returns = flags >> 4;
						classification = buffer.get(o + 16) & 0xFF;
					} else {
						returnNumber = flags & 0x07;
						returns = (flags >> 3) & 0x07;
						classification = buffer.get(o + 15) & 0x1F;
					}
					int r = 0, g = 0, bl = 0;
					if (rgbOffset >= 0) {
						r = buffer.getShort(o + rgbOffset) & 0xFFFF;
						g = buffer.getShort(o + rgbOffset + 2) & 0xFFFF;
						bl = buffer.getShort(o + rgbOffset + 4) & 0xFFFF;
					}
					visitor.point(x, y, z, intensity, classification, returnNumber, returns, r, g, bl);
				}
				index += records;
				if (progress != null && !progress.update(index, total)) {
					return false;
				}
			}
			return true;
		}
	}

	/** The coordinate system of a LAS file: a WKT (OGC) or an EPSG code of the GeoTIFF keys. */
	public record Crs(String wkt, int epsg) {
		/** Returns a short description, e.g., "EPSG:25832". */
		public String describe() {
			if (epsg > 0) {
				return "EPSG:" + epsg;
			}
			if (wkt != null) {
				int q = wkt.indexOf('"');
				int q2 = q >= 0 ? wkt.indexOf('"', q + 1) : -1;
				return q2 > q ? wkt.substring(q + 1, q2) : "WKT";
			}
			return "unknown";
		}
	}

	/**
	 * Reads the coordinate system of the variable length records (VLR, also the
	 * extended records of LAS 1.4): the OGC WKT (record 2112) or the EPSG code of
	 * the GeoTIFF keys (record 34735: projected 3072 or geographic 2048).
	 *
	 * @return the coordinate system or null if the file has none
	 */
	public static Crs readCrs(File file) throws IOException {
		try (FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.READ)) {
			ByteBuffer head = ByteBuffer.allocate(375).order(ByteOrder.LITTLE_ENDIAN);
			while (head.hasRemaining() && channel.read(head) > 0) {
			}
			head.flip();
			int headerSize = head.getShort(94) & 0xFFFF;
			long vlrs = head.getInt(100) & 0xFFFFFFFFL;
			String wkt = null;
			int epsg = 0;
			long position = headerSize;
			for (long i = 0; i < vlrs && i < 10000; i++) {
				ByteBuffer vh = readAt(channel, position, 54);
				if (vh == null) {
					break;
				}
				String user = new String(bytes(vh, 2, 16), StandardCharsets.US_ASCII).replace('\0', ' ').trim();
				int id = vh.getShort(18) & 0xFFFF;
				int length = vh.getShort(20) & 0xFFFF;
				if (user.equals("LASF_Projection")) {
					ByteBuffer body = readAt(channel, position + 54, length);
					if (body != null && id == 2112) {
						wkt = new String(bytes(body, 0, length), StandardCharsets.UTF_8).replace('\0', ' ').trim();
					} else if (body != null && id == 34735) {
						epsg = epsgOfGeoKeys(body);
					}
				}
				position += 54 + length;
			}
			/* LAS 1.4: the extended records after the points */
			int major = head.get(24) & 0xFF, minor = head.get(25) & 0xFF;
			if (wkt == null && major == 1 && minor >= 4 && headerSize >= 375) {
				long start = head.getLong(235);
				long count = head.getInt(243) & 0xFFFFFFFFL;
				position = start;
				for (long i = 0; start > 0 && i < count && i < 10000; i++) {
					ByteBuffer vh = readAt(channel, position, 60);
					if (vh == null) {
						break;
					}
					String user = new String(bytes(vh, 2, 16), StandardCharsets.US_ASCII).replace('\0', ' ').trim();
					int id = vh.getShort(18) & 0xFFFF;
					long length = vh.getLong(20);
					if (user.equals("LASF_Projection") && id == 2112 && length > 0 && length < 1 << 20) {
						ByteBuffer body = readAt(channel, position + 60, (int) length);
						if (body != null) {
							wkt = new String(bytes(body, 0, (int) length), StandardCharsets.UTF_8).replace('\0', ' ').trim();
						}
					}
					position += 60 + length;
				}
			}
			if (wkt != null && wkt.isEmpty()) {
				wkt = null;
			}
			return wkt == null && epsg <= 0 ? null : new Crs(wkt, epsg);
		}
	}

	/* The GeoTIFF keys: ProjectedCSTypeGeoKey (3072), else GeographicTypeGeoKey (2048) */
	private static int epsgOfGeoKeys(ByteBuffer b) {
		if (b.limit() < 8) {
			return 0;
		}
		int keys = b.getShort(6) & 0xFFFF;
		int projected = 0, geographic = 0;
		for (int k = 0; k < keys && 8 + k * 8 + 8 <= b.limit(); k++) {
			int o = 8 + k * 8;
			int id = b.getShort(o) & 0xFFFF, location = b.getShort(o + 2) & 0xFFFF;
			int value = b.getShort(o + 6) & 0xFFFF;
			if (location == 0 && value > 0 && value < 32767) {
				if (id == 3072) {
					projected = value;
				} else if (id == 2048) {
					geographic = value;
				}
			}
		}
		return projected > 0 ? projected : geographic;
	}

	private static ByteBuffer readAt(FileChannel channel, long position, int length) throws IOException {
		if (length < 0 || position + length > channel.size()) {
			return null;
		}
		ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
		while (b.hasRemaining()) {
			if (channel.read(b, position + b.position()) < 0) {
				return null;
			}
		}
		b.flip();
		return b;
	}

	private static byte[] bytes(ByteBuffer b, int start, int length) {
		byte[] out = new byte[length];
		for (int i = 0; i < length; i++) {
			out[i] = b.get(start + i);
		}
		return out;
	}
}
