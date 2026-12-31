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

import java.nio.charset.StandardCharsets;

/**
 * A QR code of a text (e.g. a URL or a DOI on a poster): byte mode (UTF-8),
 * error correction level M, versions 1 to 10 (up to 213 bytes). The structure
 * follows ISO/IEC 18004 (finder, timing and alignment patterns, format and
 * version information, Reed-Solomon codes over GF(256), interleaved blocks,
 * the mask with the lowest penalty).
 */
final class QrCode {

	/* Level M: the error correction codewords per block and the number of blocks (index: version) */
	private static final int[] ECC_PER_BLOCK = { -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26 };
	private static final int[] BLOCKS = { -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5 };
	/* The format bits of level M */
	private static final int LEVEL_M = 0;
	static final int MAX_VERSION = 10;

	/** The modules: [row][column], true for dark. */
	final boolean[][] modules;
	final int size;
	private final boolean[][] function;

	private QrCode(int version) {
		size = version * 4 + 17;
		modules = new boolean[size][size];
		function = new boolean[size][size];
	}

	/** The QR code of the text; null if the text is empty or too long (more than 213 bytes). */
	static QrCode of(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		byte[] data = text.trim().getBytes(StandardCharsets.UTF_8);
		for (int version = 1; version <= MAX_VERSION; version++) {
			int countBits = version <= 9 ? 8 : 16;
			int capacity = dataCodewords(version) * 8;
			if (4 + countBits + data.length * 8 <= capacity) {
				QrCode q = new QrCode(version);
				q.build(version, codewords(data, version, countBits));
				return q;
			}
		}
		return null;
	}

	/* ---------------------------------------------------------- data */

	private static int rawModules(int version) {
		int result = (16 * version + 128) * version + 64;
		if (version >= 2) {
			int align = version / 7 + 2;
			result -= (25 * align - 10) * align - 55;
			if (version >= 7) {
				result -= 36;
			}
		}
		return result;
	}

	private static int dataCodewords(int version) {
		return rawModules(version) / 8 - ECC_PER_BLOCK[version] * BLOCKS[version];
	}

	/* The data codewords (mode, count, bytes, terminator, padding) with the error correction, interleaved */
	private static byte[] codewords(byte[] data, int version, int countBits) {
		int capacity = dataCodewords(version) * 8;
		Bits bits = new Bits(capacity);
		bits.add(0b0100, 4);
		bits.add(data.length, countBits);
		for (byte b : data) {
			bits.add(b & 0xff, 8);
		}
		bits.add(0, Math.min(4, capacity - bits.length));
		bits.add(0, (8 - bits.length % 8) % 8);
		for (int pad = 0xEC; bits.length < capacity; pad ^= 0xEC ^ 0x11) {
			bits.add(pad, 8);
		}
		byte[] dataCodewords = new byte[capacity / 8];
		for (int i = 0; i < bits.length; i++) {
			if (bits.get(i)) {
				dataCodewords[i >>> 3] |= (byte) (1 << (7 - (i & 7)));
			}
		}
		return interleave(dataCodewords, version);
	}

	private static byte[] interleave(byte[] data, int version) {
		int blocks = BLOCKS[version], eccLen = ECC_PER_BLOCK[version];
		int raw = rawModules(version) / 8;
		int shortBlocks = blocks - raw % blocks, shortLen = raw / blocks;
		byte[] divisor = divisor(eccLen);
		byte[][] all = new byte[blocks][];
		for (int i = 0, k = 0; i < blocks; i++) {
			int len = shortLen - eccLen + (i < shortBlocks ? 0 : 1);
			byte[] block = new byte[shortLen + 1];
			System.arraycopy(data, k, block, 0, len);
			k += len;
			byte[] ecc = remainder(block, len, divisor);
			System.arraycopy(ecc, 0, block, shortLen + 1 - eccLen, eccLen);
			all[i] = block;
		}
		byte[] result = new byte[raw];
		int n = 0;
		for (int i = 0; i < shortLen + 1; i++) {
			for (int j = 0; j < blocks; j++) {
				/* The short blocks have no codeword at the end of the data */
				if (i != shortLen - eccLen || j >= shortBlocks) {
					result[n++] = all[j][i];
				}
			}
		}
		return result;
	}

	/* The generator polynomial of the degree (without the leading 1) */
	private static byte[] divisor(int degree) {
		byte[] result = new byte[degree];
		result[degree - 1] = 1;
		int root = 1;
		for (int i = 0; i < degree; i++) {
			for (int j = 0; j < degree; j++) {
				result[j] = (byte) multiply(result[j] & 0xff, root);
				if (j + 1 < degree) {
					result[j] ^= result[j + 1];
				}
			}
			root = multiply(root, 0x02);
		}
		return result;
	}

	private static byte[] remainder(byte[] data, int len, byte[] divisor) {
		byte[] result = new byte[divisor.length];
		for (int n = 0; n < len; n++) {
			int factor = (data[n] ^ result[0]) & 0xff;
			System.arraycopy(result, 1, result, 0, result.length - 1);
			result[result.length - 1] = 0;
			for (int i = 0; i < result.length; i++) {
				result[i] ^= (byte) multiply(divisor[i] & 0xff, factor);
			}
		}
		return result;
	}

	/* The product in GF(2^8) with the polynomial 0x11D */
	private static int multiply(int x, int y) {
		int z = 0;
		for (int i = 7; i >= 0; i--) {
			z = (z << 1) ^ ((z >>> 7) * 0x11D);
			z ^= ((y >>> i) & 1) * x;
		}
		return z;
	}

	/* ---------------------------------------------------------- modules */

	private void build(int version, byte[] codewords) {
		/* The timing patterns, the finder patterns, the alignment patterns, a placeholder of the format, the version */
		for (int i = 0; i < size; i++) {
			set(6, i, i % 2 == 0);
			set(i, 6, i % 2 == 0);
		}
		finder(3, 3);
		finder(size - 4, 3);
		finder(3, size - 4);
		int[] align = alignment(version);
		for (int i = 0; i < align.length; i++) {
			for (int j = 0; j < align.length; j++) {
				if (!(i == 0 && j == 0 || i == 0 && j == align.length - 1 || i == align.length - 1 && j == 0)) {
					for (int dy = -2; dy <= 2; dy++) {
						for (int dx = -2; dx <= 2; dx++) {
							set(align[i] + dx, align[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
						}
					}
				}
			}
		}
		format(0);
		if (version >= 7) {
			int rem = version;
			for (int i = 0; i < 12; i++) {
				rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
			}
			int bits = version << 12 | rem;
			for (int i = 0; i < 18; i++) {
				boolean bit = ((bits >>> i) & 1) != 0;
				int a = size - 11 + i % 3, b = i / 3;
				set(a, b, bit);
				set(b, a, bit);
			}
		}
		/* The codewords in the zigzag of two columns */
		int i = 0;
		for (int right = size - 1; right >= 1; right -= 2) {
			if (right == 6) {
				right = 5;
			}
			for (int vert = 0; vert < size; vert++) {
				for (int j = 0; j < 2; j++) {
					int x = right - j;
					boolean upward = ((right + 1) & 2) == 0;
					int y = upward ? size - 1 - vert : vert;
					if (!function[y][x] && i < codewords.length * 8) {
						modules[y][x] = ((codewords[i >>> 3] >>> (7 - (i & 7))) & 1) != 0;
						i++;
					}
				}
			}
		}
		/* The mask with the lowest penalty */
		int best = 0;
		long bestPenalty = Long.MAX_VALUE;
		for (int mask = 0; mask < 8; mask++) {
			mask(mask);
			format(mask);
			long p = penalty();
			if (p < bestPenalty) {
				best = mask;
				bestPenalty = p;
			}
			mask(mask);
		}
		mask(best);
		format(best);
	}

	private static int[] alignment(int version) {
		if (version == 1) {
			return new int[0];
		}
		int n = version / 7 + 2;
		int step = (version * 4 + n * 2 + 1) / (n * 2 - 2) * 2;
		int[] result = new int[n];
		result[0] = 6;
		for (int i = n - 1, pos = version * 4 + 10; i >= 1; i--, pos -= step) {
			result[i] = pos;
		}
		return result;
	}

	private void finder(int x, int y) {
		for (int dy = -4; dy <= 4; dy++) {
			for (int dx = -4; dx <= 4; dx++) {
				int d = Math.max(Math.abs(dx), Math.abs(dy)), xx = x + dx, yy = y + dy;
				if (xx >= 0 && xx < size && yy >= 0 && yy < size) {
					set(xx, yy, d != 2 && d != 4);
				}
			}
		}
	}

	/* The format bits (level M and the mask) in both copies, with the dark module */
	private void format(int mask) {
		int data = LEVEL_M << 3 | mask;
		int rem = data;
		for (int i = 0; i < 10; i++) {
			rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
		}
		int bits = (data << 10 | rem) ^ 0x5412;
		for (int i = 0; i <= 5; i++) {
			set(8, i, bit(bits, i));
		}
		set(8, 7, bit(bits, 6));
		set(8, 8, bit(bits, 7));
		set(7, 8, bit(bits, 8));
		for (int i = 9; i < 15; i++) {
			set(14 - i, 8, bit(bits, i));
		}
		for (int i = 0; i < 8; i++) {
			set(size - 1 - i, 8, bit(bits, i));
		}
		for (int i = 8; i < 15; i++) {
			set(8, size - 15 + i, bit(bits, i));
		}
		set(8, size - 8, true);
	}

	private static boolean bit(int bits, int i) {
		return ((bits >>> i) & 1) != 0;
	}

	/* A function module (column x, row y) */
	private void set(int x, int y, boolean dark) {
		modules[y][x] = dark;
		function[y][x] = true;
	}

	/* The mask on the data modules (applied twice: removed) */
	private void mask(int mask) {
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				boolean invert = switch (mask) {
				case 0 -> (x + y) % 2 == 0;
				case 1 -> y % 2 == 0;
				case 2 -> x % 3 == 0;
				case 3 -> (x + y) % 3 == 0;
				case 4 -> (x / 3 + y / 2) % 2 == 0;
				case 5 -> x * y % 2 + x * y % 3 == 0;
				case 6 -> (x * y % 2 + x * y % 3) % 2 == 0;
				default -> ((x + y) % 2 + x * y % 3) % 2 == 0;
				};
				if (invert && !function[y][x]) {
					modules[y][x] = !modules[y][x];
				}
			}
		}
	}

	/* The penalty of the masked modules: runs of one color, 2 x 2 blocks, finder-like patterns, the balance of dark and light */
	private long penalty() {
		long p = 0;
		for (int pass = 0; pass < 2; pass++) {
			for (int a = 0; a < size; a++) {
				int run = 0;
				boolean last = false;
				int pattern = 0;
				for (int b = 0; b < size; b++) {
					boolean m = pass == 0 ? modules[a][b] : modules[b][a];
					if (b > 0 && m == last) {
						run++;
						if (run == 5) {
							p += 3;
						} else if (run > 5) {
							p++;
						}
					} else {
						run = 1;
						last = m;
					}
					/* 1:1:3:1:1 with four light modules on one side */
					pattern = ((pattern << 1) | (m ? 1 : 0)) & 0x7ff;
					if (b >= 10 && (pattern == 0b00001011101 || pattern == 0b10111010000)) {
						p += 40;
					}
				}
			}
		}
		int dark = 0;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				if (modules[y][x]) {
					dark++;
				}
				if (y + 1 < size && x + 1 < size) {
					boolean m = modules[y][x];
					if (modules[y][x + 1] == m && modules[y + 1][x] == m && modules[y + 1][x + 1] == m) {
						p += 3;
					}
				}
			}
		}
		int total = size * size;
		int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
		p += Math.max(0, k) * 10L;
		return p;
	}

	/* A growing sequence of bits */
	private static final class Bits {
		private final boolean[] data;
		int length;

		Bits(int capacity) {
			data = new boolean[capacity];
		}

		void add(int value, int count) {
			for (int i = count - 1; i >= 0; i--) {
				data[length++] = ((value >>> i) & 1) != 0;
			}
		}

		boolean get(int i) {
			return data[i];
		}
	}
}
