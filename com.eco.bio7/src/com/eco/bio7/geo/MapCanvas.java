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

import java.awt.Color;
import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import javax.imageio.ImageIO;

/**
 * A page of vector graphics written as SVG or PDF (paths, text, images, clips
 * and transparency), in points with the origin at the top left. The text uses
 * the standard fonts of PDF (Helvetica, Times) and the same families in SVG; the
 * widths of the text are measured with the matching system fonts.
 */
abstract class MapCanvas {

	/** The font families: a sans serif (Helvetica, Arial) and a serif (Times). */
	enum Family {
		SANS, SERIF
	}

	/** The anchor of a text: its start, center or end at the position. */
	enum Anchor {
		START, MIDDLE, END
	}

	/** A path of lines and curves (page coordinates). */
	static final class Shape {
		final List<Object[]> ops = new ArrayList<>();

		Shape moveTo(double x, double y) {
			ops.add(new Object[] { 'M', x, y });
			return this;
		}

		Shape lineTo(double x, double y) {
			ops.add(new Object[] { 'L', x, y });
			return this;
		}

		Shape curveTo(double x1, double y1, double x2, double y2, double x, double y) {
			ops.add(new Object[] { 'C', x1, y1, x2, y2, x, y });
			return this;
		}

		Shape close() {
			ops.add(new Object[] { 'Z' });
			return this;
		}

		Shape rect(double x, double y, double w, double h) {
			return moveTo(x, y).lineTo(x + w, y).lineTo(x + w, y + h).lineTo(x, y + h).close();
		}

		Shape roundRect(double x, double y, double w, double h, double r) {
			r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
			if (r == 0) {
				return rect(x, y, w, h);
			}
			double k = 0.5523 * r;
			moveTo(x + r, y).lineTo(x + w - r, y).curveTo(x + w - r + k, y, x + w, y + r - k, x + w, y + r);
			lineTo(x + w, y + h - r).curveTo(x + w, y + h - r + k, x + w - r + k, y + h, x + w - r, y + h);
			lineTo(x + r, y + h).curveTo(x + r - k, y + h, x, y + h - r + k, x, y + h - r);
			lineTo(x, y + r).curveTo(x, y + r - k, x + r - k, y, x + r, y);
			return close();
		}

		Shape circle(double cx, double cy, double r) {
			double k = 0.5523 * r;
			moveTo(cx + r, cy).curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
			curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
			curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
			curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
			return close();
		}

		Shape polyline(double[] xs, double[] ys, int n, boolean closed) {
			for (int i = 0; i < n; i++) {
				if (i == 0) {
					moveTo(xs[i], ys[i]);
				} else {
					lineTo(xs[i], ys[i]);
				}
			}
			return closed && n > 2 ? close() : this;
		}

		boolean isEmpty() {
			return ops.isEmpty();
		}
	}

	/** The style of a path: fill and stroke (null: none), opacities, width, dashes. */
	static final class Paint {
		Color fill, stroke;
		double fillAlpha = 1, strokeAlpha = 1, width = 1;
		double[] dash;
		boolean evenOdd, roundJoin = true;

		static Paint fill(Color c, double alpha) {
			Paint p = new Paint();
			p.fill = c;
			p.fillAlpha = alpha;
			return p;
		}

		static Paint stroke(Color c, double width, double alpha) {
			Paint p = new Paint();
			p.stroke = c;
			p.width = width;
			p.strokeAlpha = alpha;
			return p;
		}

		Paint withStroke(Color c, double w, double alpha) {
			stroke = c;
			width = w;
			strokeAlpha = alpha;
			return this;
		}

		Paint dashed(double... d) {
			dash = d;
			return this;
		}
	}

	private static final FontRenderContext FRC = new FontRenderContext(null, true, true);
	private static final Map<String, Font> FONTS = new LinkedHashMap<>();

	final double width, height;

	MapCanvas(double width, double height) {
		this.width = width;
		this.height = height;
	}

	/** Draws a path. */
	abstract void draw(Shape s, Paint p);

	/** Draws a text (one line) at the baseline position, turned by degrees (clockwise). */
	abstract void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color,
			double alpha, double degrees);

	/** Draws an image (ARGB pixels) into the rectangle; smooth: interpolated when scaled. */
	abstract void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) throws IOException;

	/**
	 * Draws an image (ARGB pixels) with an affine transform: its top left corner
	 * at (e, f), its top edge to (e + a, f + b) and its left edge to (e + c, f + d)
	 * (e.g., a tilted layer), with an opacity.
	 */
	abstract void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth)
			throws IOException;

	/** The following drawings are clipped by the rectangle (until popClip). */
	abstract void pushClip(double x, double y, double w, double h);

	abstract void popClip();

	/** The following drawings are scaled (sx, sy) and moved (tx, ty) until popTransform. */
	abstract void pushTransform(double sx, double sy, double tx, double ty);

	abstract void popTransform();

	/** Writes the page. */
	abstract void write(Path file) throws IOException;

	/** The width of a text in points. */
	static double textWidth(String text, Family family, boolean bold, double size) {
		if (text == null || text.isEmpty()) {
			return 0;
		}
		Font f = font(family, bold);
		return f.getStringBounds(text, FRC).getWidth() * size / 100.0;
	}

	/** The font of the page texts in a size (e.g., for an editable text overlay of the preview). */
	static Font textFont(Family family, boolean bold, boolean italic, float size) {
		return font(family, bold).deriveFont((bold ? Font.BOLD : Font.PLAIN) | (italic ? Font.ITALIC : Font.PLAIN), size);
	}

	/** A text of the page (page points, the baseline position). */
	record Text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha) {
	}

	/**
	 * Passes the drawing on to a canvas (or nowhere: null) without the texts that
	 * are not turned; collects them in page points (with the transforms).
	 */
	static final class WithoutTexts extends MapCanvas {
		private final MapCanvas target;
		final List<Text> texts = new ArrayList<>();
		private final List<double[]> stack = new ArrayList<>();
		private double sx = 1, sy = 1, tx, ty;

		WithoutTexts(MapCanvas target) {
			super(target == null ? 0 : target.width, target == null ? 0 : target.height);
			this.target = target;
		}

		@Override
		void draw(Shape s, Paint p) {
			if (target != null) {
				target.draw(s, p);
			}
		}

		@Override
		void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha,
				double degrees) {
			if (degrees != 0) {
				if (target != null) {
					target.text(text, x, y, family, bold, italic, size, anchor, color, alpha, degrees);
				}
			} else if (text != null && !text.isBlank()) {
				texts.add(new Text(text, sx * x + tx, sy * y + ty, family, bold, italic, size * Math.sqrt(Math.abs(sx * sy)), anchor, color, alpha));
			}
		}

		@Override
		void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) throws IOException {
			if (target != null) {
				target.image(argb, w, h, x, y, dw, dh, smooth);
			}
		}

		@Override
		void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth) throws IOException {
			if (target != null) {
				target.image(argb, w, h, a, b, c, d, e, f, alpha, smooth);
			}
		}

		@Override
		void pushClip(double x, double y, double w, double h) {
			if (target != null) {
				target.pushClip(x, y, w, h);
			}
		}

		@Override
		void popClip() {
			if (target != null) {
				target.popClip();
			}
		}

		@Override
		void pushTransform(double sx2, double sy2, double tx2, double ty2) {
			stack.add(new double[] { sx, sy, tx, ty });
			tx += sx * tx2;
			ty += sy * ty2;
			sx *= sx2;
			sy *= sy2;
			if (target != null) {
				target.pushTransform(sx2, sy2, tx2, ty2);
			}
		}

		@Override
		void popTransform() {
			if (!stack.isEmpty()) {
				double[] t = stack.remove(stack.size() - 1);
				sx = t[0];
				sy = t[1];
				tx = t[2];
				ty = t[3];
			}
			if (target != null) {
				target.popTransform();
			}
		}

		@Override
		void write(Path file) {
			throw new UnsupportedOperationException();
		}
	}

	/* The system font with the metrics of Helvetica or Times (size 100) */
	private static synchronized Font font(Family family, boolean bold) {
		String key = family + (bold ? "B" : "");
		return FONTS.computeIfAbsent(key, k -> {
			String[] names = family == Family.SANS ? new String[] { "Helvetica", "Arial", "Liberation Sans", "SansSerif" }
					: new String[] { "Times", "Times New Roman", "Liberation Serif", "Serif" };
			java.util.Set<String> available = new java.util.HashSet<>();
			try {
				for (String n : java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()) {
					available.add(n);
				}
			} catch (RuntimeException | Error e) {
				/* Without fonts of the system: the logical font */
			}
			String name = names[names.length - 1];
			for (String n : names) {
				if (available.contains(n)) {
					name = n;
					break;
				}
			}
			return new Font(name, bold ? Font.BOLD : Font.PLAIN, 100);
		});
	}

	static String f(double v) {
		if (Math.abs(v) < 0.0005) {
			return "0";
		}
		String s = String.format(Locale.ROOT, "%.3f", v);
		int i = s.length();
		while (s.charAt(i - 1) == '0') {
			i--;
		}
		if (s.charAt(i - 1) == '.') {
			i--;
		}
		return s.substring(0, i);
	}

	/* ------------------------------------------------------------------ SVG */

	/** The page as SVG (the images as PNG). */
	static final class Svg extends MapCanvas {
		private final StringBuilder body = new StringBuilder(), defs = new StringBuilder();
		private int clips;
		private final List<Integer> open = new ArrayList<>();

		Svg(double width, double height) {
			super(width, height);
		}

		@Override
		void draw(Shape s, Paint p) {
			if (s.isEmpty()) {
				return;
			}
			StringBuilder d = new StringBuilder();
			for (Object[] o : s.ops) {
				char c = (Character) o[0];
				d.append(c);
				for (int i = 1; i < o.length; i++) {
					d.append(i == 1 ? "" : " ").append(f((Double) o[i]));
				}
			}
			body.append("<path d=\"").append(d).append('"');
			body.append(" fill=\"").append(p.fill == null ? "none" : hex(p.fill)).append('"');
			if (p.fill != null && p.fillAlpha < 1) {
				body.append(" fill-opacity=\"").append(f(p.fillAlpha)).append('"');
			}
			if (p.fill != null && p.evenOdd) {
				body.append(" fill-rule=\"evenodd\"");
			}
			if (p.stroke != null) {
				body.append(" stroke=\"").append(hex(p.stroke)).append("\" stroke-width=\"").append(f(p.width)).append('"');
				if (p.strokeAlpha < 1) {
					body.append(" stroke-opacity=\"").append(f(p.strokeAlpha)).append('"');
				}
				body.append(p.roundJoin ? " stroke-linejoin=\"round\" stroke-linecap=\"round\"" : " stroke-miterlimit=\"4\"");
				if (p.dash != null) {
					body.append(" stroke-dasharray=\"");
					for (int i = 0; i < p.dash.length; i++) {
						body.append(i > 0 ? " " : "").append(f(p.dash[i]));
					}
					body.append('"');
				}
			}
			body.append("/>\n");
		}

		@Override
		void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha,
				double degrees) {
			if (text == null || text.isEmpty()) {
				return;
			}
			body.append("<text x=\"").append(f(x)).append("\" y=\"").append(f(y)).append('"');
			body.append(" font-family=\"").append(family == Family.SANS ? "Helvetica, Arial, sans-serif" : "Times, 'Times New Roman', serif").append('"');
			body.append(" font-size=\"").append(f(size)).append('"');
			if (bold) {
				body.append(" font-weight=\"bold\"");
			}
			if (italic) {
				body.append(" font-style=\"italic\"");
			}
			if (anchor != Anchor.START) {
				body.append(" text-anchor=\"").append(anchor == Anchor.MIDDLE ? "middle" : "end").append('"');
			}
			body.append(" fill=\"").append(hex(color)).append('"');
			if (alpha < 1) {
				body.append(" fill-opacity=\"").append(f(alpha)).append('"');
			}
			if (degrees != 0) {
				body.append(" transform=\"rotate(").append(f(degrees)).append(' ').append(f(x)).append(' ').append(f(y)).append(")\"");
			}
			body.append('>').append(escape(text)).append("</text>\n");
		}

		@Override
		void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) throws IOException {
			BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			bi.setRGB(0, 0, w, h, argb, 0, w);
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			ImageIO.write(bi, "png", png);
			body.append("<image x=\"").append(f(x)).append("\" y=\"").append(f(y)).append("\" width=\"").append(f(dw)).append("\" height=\"").append(f(dh))
					.append("\" preserveAspectRatio=\"none\"");
			if (!smooth) {
				body.append(" style=\"image-rendering:pixelated\"");
			}
			body.append(" xlink:href=\"data:image/png;base64,").append(Base64.getEncoder().encodeToString(png.toByteArray())).append("\"/>\n");
		}

		@Override
		void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth) throws IOException {
			BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			bi.setRGB(0, 0, w, h, argb, 0, w);
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			ImageIO.write(bi, "png", png);
			body.append("<image x=\"0\" y=\"0\" width=\"").append(w).append("\" height=\"").append(h).append("\" preserveAspectRatio=\"none\" transform=\"matrix(")
					.append(f(a / w)).append(' ').append(f(b / w)).append(' ').append(f(c / h)).append(' ').append(f(d / h)).append(' ').append(f(e)).append(' ')
					.append(f(f)).append(")\"");
			if (alpha < 1) {
				body.append(" opacity=\"").append(f(alpha)).append('"');
			}
			if (!smooth) {
				body.append(" style=\"image-rendering:pixelated\"");
			}
			body.append(" xlink:href=\"data:image/png;base64,").append(Base64.getEncoder().encodeToString(png.toByteArray())).append("\"/>\n");
		}

		@Override
		void pushClip(double x, double y, double w, double h) {
			int id = ++clips;
			defs.append("<clipPath id=\"c").append(id).append("\"><rect x=\"").append(f(x)).append("\" y=\"").append(f(y)).append("\" width=\"")
					.append(f(w)).append("\" height=\"").append(f(h)).append("\"/></clipPath>\n");
			body.append("<g clip-path=\"url(#c").append(id).append(")\">\n");
			open.add(id);
		}

		@Override
		void popClip() {
			if (!open.isEmpty()) {
				open.remove(open.size() - 1);
				body.append("</g>\n");
			}
		}

		@Override
		void pushTransform(double sx, double sy, double tx, double ty) {
			body.append("<g transform=\"matrix(").append(f(sx)).append(" 0 0 ").append(f(sy)).append(' ').append(f(tx)).append(' ').append(f(ty))
					.append(")\">\n");
			open.add(0);
		}

		@Override
		void popTransform() {
			popClip();
		}

		@Override
		void write(Path file) throws IOException {
			while (!open.isEmpty()) {
				popClip();
			}
			StringBuilder s = new StringBuilder();
			s.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
			s.append("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" version=\"1.1\" width=\"").append(f(width))
					.append("pt\" height=\"").append(f(height)).append("pt\" viewBox=\"0 0 ").append(f(width)).append(' ').append(f(height)).append("\">\n");
			if (defs.length() > 0) {
				s.append("<defs>\n").append(defs).append("</defs>\n");
			}
			s.append(body).append("</svg>\n");
			Files.writeString(file, s, StandardCharsets.UTF_8);
		}

		/** The SVG as text (e.g., for a preview). */
		String text() throws IOException {
			Path tmp = Files.createTempFile("map", ".svg");
			try {
				write(tmp);
				return Files.readString(tmp, StandardCharsets.UTF_8);
			} finally {
				Files.deleteIfExists(tmp);
			}
		}

		private static String hex(Color c) {
			return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
		}

		private static String escape(String t) {
			return t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
		}
	}

	/* -------------------------------------------------------------- Bounds */

	/** Measures the bounds of the drawings (nothing is drawn). */
	static final class Bounds extends MapCanvas {
		private double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;

		Bounds(double width, double height) {
			super(width, height);
		}

		private void add(double x, double y, double r) {
			x0 = Math.min(x0, x - r);
			y0 = Math.min(y0, y - r);
			x1 = Math.max(x1, x + r);
			y1 = Math.max(y1, y + r);
		}

		@Override
		void draw(Shape s, Paint p) {
			double r = p.stroke != null ? p.width / 2 : 0;
			for (Object[] o : s.ops) {
				for (int i = 1; i + 1 < o.length; i += 2) {
					add((Double) o[i], (Double) o[i + 1], r);
				}
			}
		}

		@Override
		void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha,
				double degrees) {
			if (text == null || text.isEmpty()) {
				return;
			}
			double w = textWidth(text, family, bold, size);
			double dx = anchor == Anchor.START ? 0 : anchor == Anchor.MIDDLE ? -w / 2 : -w;
			add(x + dx, y - size * 0.8, 0);
			add(x + dx + w, y + size * 0.25, 0);
		}

		@Override
		void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) {
			add(x, y, 0);
			add(x + dw, y + dh, 0);
		}

		@Override
		void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth) {
			add(e, f, 0);
			add(e + a, f + b, 0);
			add(e + c, f + d, 0);
			add(e + a + c, f + b + d, 0);
		}

		@Override
		void pushClip(double x, double y, double w, double h) {
		}

		@Override
		void popClip() {
		}

		@Override
		void pushTransform(double sx, double sy, double tx, double ty) {
		}

		@Override
		void popTransform() {
		}

		@Override
		void write(Path file) {
		}

		/** The bounds (x, y, width, height) with a margin, null if nothing was drawn. */
		double[] rect(double margin) {
			return x0 > x1 ? null : new double[] { x0 - margin, y0 - margin, x1 - x0 + 2 * margin, y1 - y0 + 2 * margin };
		}
	}

	/* --------------------------------------------------------------- Image */

	/** The page drawn into an image (Java2D), e.g., for a preview or PNG. */
	static final class Picture extends MapCanvas {
		final BufferedImage image;
		private final java.awt.Graphics2D g;
		private final java.util.ArrayDeque<java.awt.Shape> clipsStack = new java.util.ArrayDeque<>();

		private final java.util.ArrayDeque<java.awt.geom.AffineTransform> transforms = new java.util.ArrayDeque<>();

		/** A page of width x height points drawn with the scale (pixels per point). */
		Picture(double width, double height, double scale) {
			this(width, height, scale, false, 0, 0);
		}

		/**
		 * A part of a page (width x height points from x, y) drawn with the scale,
		 * transparent or white.
		 */
		Picture(double width, double height, double scale, boolean transparent, double x, double y) {
			super(width, height);
			image = new BufferedImage(Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale)),
					transparent ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
			g = image.createGraphics();
			if (!transparent) {
				g.setColor(Color.WHITE);
				g.fillRect(0, 0, image.getWidth(), image.getHeight());
			}
			g.scale(scale, scale);
			g.translate(-x, -y);
			g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
			g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setRenderingHint(java.awt.RenderingHints.KEY_STROKE_CONTROL, java.awt.RenderingHints.VALUE_STROKE_PURE);
			g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON);
		}

		@Override
		void draw(Shape s, Paint p) {
			java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double(p.evenOdd ? java.awt.geom.Path2D.WIND_EVEN_ODD : java.awt.geom.Path2D.WIND_NON_ZERO);
			for (Object[] o : s.ops) {
				switch ((Character) o[0]) {
				case 'M' -> path.moveTo((Double) o[1], (Double) o[2]);
				case 'L' -> path.lineTo((Double) o[1], (Double) o[2]);
				case 'C' -> path.curveTo((Double) o[1], (Double) o[2], (Double) o[3], (Double) o[4], (Double) o[5], (Double) o[6]);
				default -> path.closePath();
				}
			}
			if (p.fill != null) {
				g.setColor(alpha(p.fill, p.fillAlpha));
				g.fill(path);
			}
			if (p.stroke != null) {
				g.setColor(alpha(p.stroke, p.strokeAlpha));
				float[] dash = null;
				if (p.dash != null) {
					dash = new float[p.dash.length];
					for (int i = 0; i < dash.length; i++) {
						dash[i] = (float) p.dash[i];
					}
				}
				g.setStroke(new java.awt.BasicStroke((float) p.width, p.roundJoin ? java.awt.BasicStroke.CAP_ROUND : java.awt.BasicStroke.CAP_BUTT,
						p.roundJoin ? java.awt.BasicStroke.JOIN_ROUND : java.awt.BasicStroke.JOIN_MITER, 4f, dash, 0f));
				g.draw(path);
			}
		}

		@Override
		void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha,
				double degrees) {
			if (text == null || text.isEmpty()) {
				return;
			}
			Font f = font(family, bold).deriveFont((bold ? Font.BOLD : Font.PLAIN) | (italic ? Font.ITALIC : 0), (float) size);
			double w = textWidth(text, family, bold, size);
			double dx = anchor == Anchor.START ? 0 : anchor == Anchor.MIDDLE ? -w / 2 : -w;
			java.awt.geom.AffineTransform t = g.getTransform();
			g.translate(x, y);
			g.rotate(Math.toRadians(degrees));
			g.setFont(f);
			g.setColor(alpha(color, alpha));
			g.drawString(text, (float) dx, 0f);
			g.setTransform(t);
		}

		@Override
		void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) {
			BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			bi.setRGB(0, 0, w, h, argb, 0, w);
			g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
					smooth ? java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR : java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			g.drawImage(bi, new java.awt.geom.AffineTransform(dw / w, 0, 0, dh / h, x, y), null);
		}

		@Override
		void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth) {
			BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
			bi.setRGB(0, 0, w, h, argb, 0, w);
			g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
					smooth ? java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR : java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
			java.awt.Composite old = g.getComposite();
			if (alpha < 1) {
				g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, (float) Math.max(0, alpha)));
			}
			g.drawImage(bi, new java.awt.geom.AffineTransform(a / w, b / w, c / h, d / h, e, f), null);
			g.setComposite(old);
		}

		@Override
		void pushClip(double x, double y, double w, double h) {
			clipsStack.push(g.getClip() == null ? new java.awt.geom.Rectangle2D.Double(-1e6, -1e6, 2e6, 2e6) : g.getClip());
			g.clip(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
		}

		@Override
		void popClip() {
			if (!clipsStack.isEmpty()) {
				g.setClip(clipsStack.pop());
			}
		}

		@Override
		void pushTransform(double sx, double sy, double tx, double ty) {
			transforms.push(g.getTransform());
			g.transform(new java.awt.geom.AffineTransform(sx, 0, 0, sy, tx, ty));
		}

		@Override
		void popTransform() {
			if (!transforms.isEmpty()) {
				g.setTransform(transforms.pop());
			}
		}

		/** Ends the drawing. */
		void dispose() {
			g.dispose();
		}

		@Override
		void write(Path file) throws IOException {
			g.dispose();
			ImageIO.write(image, "png", file.toFile());
		}

		private static Color alpha(Color c, double a) {
			return a >= 1 ? c : new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * Math.max(0, a)));
		}
	}

	/* ------------------------------------------------------------------ PDF */

	/** The page as PDF 1.4 (compressed content and images, the standard fonts). */
	static final class Pdf extends MapCanvas {
		private static final String[] FONT_NAMES = { "Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique", "Times-Roman",
				"Times-Bold", "Times-Italic", "Times-BoldItalic" };
		private static final Charset WIN_ANSI = Charset.forName("windows-1252");
		private final StringBuilder content = new StringBuilder();
		private final Map<String, String> states = new LinkedHashMap<>();
		private final List<byte[][]> images = new ArrayList<>();
		private final List<int[]> imageInfo = new ArrayList<>();
		/* The contents of the pages before the current one */
		private final List<String> pages = new ArrayList<>();
		private final String title;
		/* The images already in the file (the same image drawn again, e.g. on several pages): their index */
		private final Map<String, Integer> imageIds = new LinkedHashMap<>();
		/* The trim box (the page for a print shop) at the offset with the bleed around it, null without */
		private double[] boxes;

		/** The page (w x h at the offset) and its bleed for a print shop: the trim and bleed boxes of the pages. */
		void boxes(double offset, double bleed, double w, double h) {
			boxes = new double[] { offset, bleed, w, h };
		}

		Pdf(double width, double height, String title) {
			super(width, height);
			this.title = title;
			/* The origin at the top left (y down), as in SVG */
			content.append("1 0 0 -1 0 ").append(f(height)).append(" cm\n");
		}

		@Override
		void draw(Shape s, Paint p) {
			if (s.isEmpty() || (p.fill == null && p.stroke == null)) {
				return;
			}
			content.append("q\n");
			content.append(state(p.fill != null ? p.fillAlpha : 1, p.stroke != null ? p.strokeAlpha : 1));
			if (p.fill != null) {
				content.append(rgb(p.fill)).append(" rg\n");
			}
			if (p.stroke != null) {
				content.append(rgb(p.stroke)).append(" RG ").append(f(p.width)).append(" w ").append(p.roundJoin ? "1 j 1 J" : "0 j 0 J").append('\n');
				if (p.dash != null) {
					content.append('[');
					for (int i = 0; i < p.dash.length; i++) {
						content.append(i > 0 ? " " : "").append(f(p.dash[i]));
					}
					content.append("] 0 d\n");
				}
			}
			for (Object[] o : s.ops) {
				char c = (Character) o[0];
				switch (c) {
				case 'M' -> content.append(f((Double) o[1])).append(' ').append(f((Double) o[2])).append(" m\n");
				case 'L' -> content.append(f((Double) o[1])).append(' ').append(f((Double) o[2])).append(" l\n");
				case 'C' -> content.append(f((Double) o[1])).append(' ').append(f((Double) o[2])).append(' ').append(f((Double) o[3])).append(' ')
						.append(f((Double) o[4])).append(' ').append(f((Double) o[5])).append(' ').append(f((Double) o[6])).append(" c\n");
				default -> content.append("h\n");
				}
			}
			if (p.fill != null && p.stroke != null) {
				content.append(p.evenOdd ? "B*" : "B");
			} else if (p.fill != null) {
				content.append(p.evenOdd ? "f*" : "f");
			} else {
				content.append("S");
			}
			content.append("\nQ\n");
		}

		@Override
		void text(String text, double x, double y, Family family, boolean bold, boolean italic, double size, Anchor anchor, Color color, double alpha,
				double degrees) {
			if (text == null || text.isEmpty()) {
				return;
			}
			int font = (family == Family.SANS ? 0 : 4) + (bold ? 1 : 0) + (italic ? 2 : 0);
			double w = textWidth(text, family, bold, size);
			double dx = anchor == Anchor.START ? 0 : anchor == Anchor.MIDDLE ? -w / 2 : -w;
			double a = Math.toRadians(degrees), cos = Math.cos(a), sin = Math.sin(a);
			content.append("q\n").append(state(alpha, 1)).append(rgb(color)).append(" rg\n");
			/* Turned (clockwise on the page) and not mirrored by the y axis of the page */
			content.append("BT\n/F").append(font + 1).append(' ').append(f(size)).append(" Tf\n");
			content.append(f(cos)).append(' ').append(f(sin)).append(' ').append(f(sin)).append(' ').append(f(-cos)).append(' ').append(f(x + dx * cos))
					.append(' ').append(f(y + dx * sin)).append(" Tm\n");
			content.append('(').append(pdfString(text)).append(") Tj\nET\nQ\n");
		}

		@Override
		void image(int[] argb, int w, int h, double x, double y, double dw, double dh, boolean smooth) throws IOException {
			int id = addImage(argb, w, h, smooth);
			content.append("q\n").append(f(dw)).append(" 0 0 ").append(f(-dh)).append(' ').append(f(x)).append(' ').append(f(y + dh)).append(" cm\n/Im")
					.append(id + 1).append(" Do\nQ\n");
		}

		@Override
		void image(int[] argb, int w, int h, double a, double b, double c, double d, double e, double f, double alpha, boolean smooth) throws IOException {
			int id = addImage(argb, w, h, smooth);
			/* The unit square of the image has its top at 1 (the page is drawn with y down) */
			content.append("q\n").append(state(alpha, 1)).append(f(a)).append(' ').append(f(b)).append(' ').append(f(-c)).append(' ').append(f(-d)).append(' ')
					.append(f(e + c)).append(' ').append(f(f + d)).append(" cm\n/Im").append(id + 1).append(" Do\nQ\n");
		}

		/** Ends the page: the next drawings are on a new page (of the same size). */
		void nextPage() {
			pages.add(content.toString());
			content.setLength(0);
			content.append("1 0 0 -1 0 ").append(f(height)).append(" cm\n");
		}

		/* An image as XObject (with a soft mask for transparent pixels): its index */
		private int addImage(int[] argb, int w, int h, boolean smooth) throws IOException {
			long hash = 0xcbf29ce484222325L;
			for (int v : argb) {
				hash = (hash ^ v) * 0x100000001b3L;
			}
			String key = w + "x" + h + (smooth ? "s" : "") + ":" + java.util.Arrays.hashCode(argb) + ":" + hash;
			Integer known = imageIds.get(key);
			if (known != null) {
				return known;
			}
			byte[] rgb = new byte[w * h * 3];
			byte[] alpha = null;
			for (int i = 0; i < argb.length; i++) {
				int c = argb[i];
				rgb[3 * i] = (byte) (c >> 16);
				rgb[3 * i + 1] = (byte) (c >> 8);
				rgb[3 * i + 2] = (byte) c;
				int a = c >>> 24;
				if (a != 255) {
					if (alpha == null) {
						alpha = new byte[w * h];
						java.util.Arrays.fill(alpha, 0, i, (byte) 255);
					}
				}
				if (alpha != null) {
					alpha[i] = (byte) a;
				}
			}
			int id = images.size();
			images.add(new byte[][] { deflate(rgb), alpha == null ? null : deflate(alpha) });
			imageInfo.add(new int[] { w, h, smooth ? 1 : 0 });
			imageIds.put(key, id);
			return id;
		}

		@Override
		void pushClip(double x, double y, double w, double h) {
			content.append("q\n").append(f(x)).append(' ').append(f(y)).append(' ').append(f(w)).append(' ').append(f(h)).append(" re W n\n");
		}

		@Override
		void popClip() {
			content.append("Q\n");
		}

		@Override
		void pushTransform(double sx, double sy, double tx, double ty) {
			content.append("q\n").append(f(sx)).append(" 0 0 ").append(f(sy)).append(' ').append(f(tx)).append(' ').append(f(ty)).append(" cm\n");
		}

		@Override
		void popTransform() {
			content.append("Q\n");
		}

		@Override
		void write(Path file) throws IOException {
			List<byte[]> objects = new ArrayList<>();
			List<String> all = new ArrayList<>(pages);
			all.add(content.toString());
			/* 1 catalog, 2 pages, 3 info, then the fonts, the images and a page and its content for each page */
			int fontStart = 4;
			int nFonts = FONT_NAMES.length;
			int imageStart = fontStart + nFonts;
			StringBuilder res = new StringBuilder("<< /ProcSet [/PDF /Text /ImageC /ImageB] /Font <<");
			for (int i = 0; i < nFonts; i++) {
				res.append(" /F").append(i + 1).append(' ').append(fontStart + i).append(" 0 R");
			}
			res.append(" >>");
			if (!images.isEmpty()) {
				res.append(" /XObject <<");
				int obj = imageStart;
				for (int i = 0; i < images.size(); i++) {
					res.append(" /Im").append(i + 1).append(' ').append(obj).append(" 0 R");
					obj += images.get(i)[1] == null ? 1 : 2;
				}
				res.append(" >>");
			}
			if (!states.isEmpty()) {
				res.append(" /ExtGState <<");
				for (Map.Entry<String, String> e : states.entrySet()) {
					res.append(" /").append(e.getValue()).append(" << /Type /ExtGState ").append(e.getKey()).append(" >>");
				}
				res.append(" >>");
			}
			res.append(" >>");
			int pageStart = imageStart;
			for (byte[][] im : images) {
				pageStart += im[1] == null ? 1 : 2;
			}
			StringBuilder kids = new StringBuilder();
			for (int i = 0; i < all.size(); i++) {
				kids.append(i > 0 ? " " : "").append(pageStart + 2 * i).append(" 0 R");
			}
			objects.add(ascii("<< /Type /Catalog /Pages 2 0 R >>"));
			objects.add(ascii("<< /Type /Pages /Kids [" + kids + "] /Count " + all.size() + " >>"));
			String date = new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date());
			objects.add(ascii("<< /Title (" + pdfString(title == null ? "Map" : title) + ") /Creator (Bio7 Geo map layout) /CreationDate (D:" + date + ") >>"));
			for (String name : FONT_NAMES) {
				objects.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /" + name + " /Encoding /WinAnsiEncoding >>"));
			}
			int obj = imageStart;
			for (int i = 0; i < images.size(); i++) {
				byte[][] im = images.get(i);
				int[] info = imageInfo.get(i);
				String common = "/Type /XObject /Subtype /Image /Width " + info[0] + " /Height " + info[1] + " /BitsPerComponent 8 /Filter /FlateDecode"
						+ (info[2] == 1 ? " /Interpolate true" : "");
				objects.add(stream(common + " /ColorSpace /DeviceRGB" + (im[1] != null ? " /SMask " + (obj + 1) + " 0 R" : ""), im[0]));
				if (im[1] != null) {
					objects.add(stream(common + " /ColorSpace /DeviceGray", im[1]));
				}
				obj += im[1] == null ? 1 : 2;
			}
			for (int i = 0; i < all.size(); i++) {
				String box = "";
				if (boxes != null) {
					double o = boxes[0], b = boxes[1];
					box = " /TrimBox [" + f(o) + " " + f(o) + " " + f(o + boxes[2]) + " " + f(o + boxes[3]) + "] /BleedBox [" + f(o - b) + " " + f(o - b) + " "
							+ f(o + boxes[2] + b) + " " + f(o + boxes[3] + b) + "]";
				}
				objects.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(width) + " " + f(height) + "]" + box + " /Resources " + res + " /Contents "
						+ (pageStart + 2 * i + 1) + " 0 R >>"));
				objects.add(stream("", deflate(all.get(i).getBytes(WIN_ANSI))));
			}
			try (OutputStream out = Files.newOutputStream(file)) {
				ByteArrayOutputStream pdf = new ByteArrayOutputStream();
				pdf.write(ascii("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n"));
				long[] offsets = new long[objects.size()];
				for (int i = 0; i < objects.size(); i++) {
					offsets[i] = pdf.size();
					pdf.write(ascii((i + 1) + " 0 obj\n"));
					pdf.write(objects.get(i));
					pdf.write(ascii("\nendobj\n"));
				}
				long xref = pdf.size();
				StringBuilder x = new StringBuilder("xref\n0 " + (objects.size() + 1) + "\n0000000000 65535 f \n");
				for (long o : offsets) {
					x.append(String.format(Locale.ROOT, "%010d 00000 n \n", o));
				}
				x.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R /Info 3 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
				pdf.write(ascii(x.toString()));
				pdf.writeTo(out);
			}
		}

		/* The graphics state with the opacities (shared per value) */
		private String state(double fillAlpha, double strokeAlpha) {
			if (fillAlpha >= 1 && strokeAlpha >= 1) {
				return "";
			}
			String key = "/ca " + f(fillAlpha) + " /CA " + f(strokeAlpha);
			String name = states.computeIfAbsent(key, k -> "GS" + (states.size() + 1));
			return "/" + name + " gs\n";
		}

		private static String rgb(Color c) {
			return f(c.getRed() / 255.0) + " " + f(c.getGreen() / 255.0) + " " + f(c.getBlue() / 255.0);
		}

		/* A string in WinAnsi (characters without a code as ?), escaped */
		private static String pdfString(String t) {
			byte[] b = t.getBytes(WIN_ANSI);
			StringBuilder s = new StringBuilder();
			for (byte x : b) {
				char c = (char) (x & 0xff);
				if (c == '(' || c == ')' || c == '\\') {
					s.append('\\').append(c);
				} else if (c < 32) {
					s.append(' ');
				} else {
					s.append(c);
				}
			}
			return s.toString();
		}

		private static byte[] ascii(String s) {
			return s.getBytes(StandardCharsets.ISO_8859_1);
		}

		private static byte[] stream(String dict, byte[] data) throws IOException {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			o.write(ascii("<< " + dict + (dict.contains("/Filter") ? "" : " /Filter /FlateDecode") + " /Length " + data.length + " >>\nstream\n"));
			o.write(data);
			o.write(ascii("\nendstream"));
			return o.toByteArray();
		}

		private static byte[] deflate(byte[] data) throws IOException {
			ByteArrayOutputStream o = new ByteArrayOutputStream();
			try (DeflaterOutputStream d = new DeflaterOutputStream(o, new Deflater(Deflater.BEST_COMPRESSION))) {
				d.write(data);
			}
			return o.toByteArray();
		}
	}
}
