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

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Image;
import java.awt.MultipleGradientPaint;
import java.awt.Paint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.BufferedImageOp;
import java.awt.image.ImageObserver;
import java.awt.image.RenderedImage;
import java.awt.image.renderable.RenderableImage;
import java.io.IOException;
import java.nio.file.Path;
import java.text.AttributedCharacterIterator;
import java.util.Map;

/**
 * A Graphics2D that passes the drawing on to a {@link MapCanvas} as vectors:
 * paths (filled and stroked), texts as outlines, images and rectangular clips.
 * Used to put SVG plots (of R or Python) into the PDF, SVG and PNG map export
 * as vectors, rendered by jsvg. Gradients are drawn with their first color.
 */
final class MapGraphics extends Graphics2D {

	private static final Graphics2D SCRATCH = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();

	private final MapCanvas canvas;
	/* the opacity of the whole drawing, white (and near white) not drawn */
	private final double opacity;
	private final boolean whiteTransparent;
	private AffineTransform tx;
	private Area clip;
	private Paint paint = Color.black;
	private Color background = Color.white;
	private Stroke stroke = new BasicStroke();
	private Composite composite = AlphaComposite.SrcOver;
	private Font font = new Font("SansSerif", Font.PLAIN, 12);
	private final RenderingHints hints = new RenderingHints(null);
	private IOException error;

	private MapGraphics(MapCanvas canvas, double opacity, boolean whiteTransparent) {
		this.canvas = canvas;
		this.opacity = opacity;
		this.whiteTransparent = whiteTransparent;
	}

	/*
	 * JSVG refuses documents with more than 2000 drawn elements by default; a plot
	 * of R or Python with many points has far more (one path per point). The
	 * nesting limits (against recursive files) stay as they are.
	 */
	private static final com.github.weisj.jsvg.parser.LoaderContext SVG_CONTEXT = com.github.weisj.jsvg.parser.LoaderContext.builder()
			.documentLimits(new com.github.weisj.jsvg.parser.DocumentLimits(com.github.weisj.jsvg.parser.DocumentLimits.DEFAULT.maxNestingDepth(),
					com.github.weisj.jsvg.parser.DocumentLimits.DEFAULT.maxUseNestingDepth(), 1_000_000))
			.build();

	/** Loads an SVG file (also a plot with many elements); null if it cannot be read. */
	static com.github.weisj.jsvg.SVGDocument loadSvg(String file) throws IOException {
		return new com.github.weisj.jsvg.parser.SVGLoader().load(Path.of(file).toUri().toURL(), SVG_CONTEXT);
	}

	/**
	 * Draws an SVG file as vectors into the rectangle of the canvas (page units).
	 *
	 * @return false if the SVG could not be read
	 */
	static boolean drawSvg(MapCanvas canvas, String file, double x, double y, double w, double h, double opacity, boolean whiteTransparent) throws IOException {
		com.github.weisj.jsvg.SVGDocument doc;
		try {
			doc = loadSvg(file);
		} catch (IOException | RuntimeException e) {
			return false;
		}
		if (doc == null || w <= 0 || h <= 0) {
			return false;
		}
		MapGraphics g = new MapGraphics(canvas, opacity, whiteTransparent);
		g.tx = AffineTransform.getTranslateInstance(x, y);
		g.clip = new Area(new Rectangle2D.Double(x, y, w, h));
		g.hints.put(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		doc.render((java.awt.Component) null, g, new com.github.weisj.jsvg.view.ViewBox(0, 0, (float) w, (float) h));
		g.dispose();
		if (g.error != null) {
			throw g.error;
		}
		return true;
	}

	private MapGraphics copy() {
		MapGraphics g = new MapGraphics(canvas, opacity, whiteTransparent);
		g.tx = new AffineTransform(tx);
		g.clip = clip == null ? null : new Area(clip);
		g.paint = paint;
		g.background = background;
		g.stroke = stroke;
		g.composite = composite;
		g.font = font;
		g.hints.putAll(hints);
		return g;
	}

	/* ---------------------------------------------------------------- output */

	/* the color and opacity of the current paint, null: not drawn */
	private Color color() {
		Color c = paint instanceof Color col ? col
				: paint instanceof GradientPaint gp ? gp.getColor1() : paint instanceof MultipleGradientPaint mp ? mp.getColors()[0] : Color.gray;
		if (whiteTransparent && c.getRed() > 245 && c.getGreen() > 245 && c.getBlue() > 245) {
			return null;
		}
		return c;
	}

	private double alpha(Color c) {
		double a = c.getAlpha() / 255.0 * opacity;
		if (composite instanceof AlphaComposite ac) {
			a *= ac.getAlpha();
		}
		return a;
	}

	/* the path in canvas coordinates */
	private static MapCanvas.Shape path(Shape device) {
		MapCanvas.Shape s = new MapCanvas.Shape();
		double[] c = new double[6];
		double cx = 0, cy = 0, sx = 0, sy = 0;
		for (PathIterator it = device.getPathIterator(null); !it.isDone(); it.next()) {
			switch (it.currentSegment(c)) {
			case PathIterator.SEG_MOVETO -> {
				s.moveTo(c[0], c[1]);
				cx = sx = c[0];
				cy = sy = c[1];
			}
			case PathIterator.SEG_LINETO -> {
				s.lineTo(c[0], c[1]);
				cx = c[0];
				cy = c[1];
			}
			case PathIterator.SEG_QUADTO -> {
				/* as a cubic curve */
				s.curveTo(cx + 2.0 / 3 * (c[0] - cx), cy + 2.0 / 3 * (c[1] - cy), c[2] + 2.0 / 3 * (c[0] - c[2]), c[3] + 2.0 / 3 * (c[1] - c[3]), c[2], c[3]);
				cx = c[2];
				cy = c[3];
			}
			case PathIterator.SEG_CUBICTO -> {
				s.curveTo(c[0], c[1], c[2], c[3], c[4], c[5]);
				cx = c[4];
				cy = c[5];
			}
			case PathIterator.SEG_CLOSE -> {
				s.close();
				cx = sx;
				cy = sy;
			}
			default -> {
			}
			}
		}
		return s;
	}

	/* draws within the clip (as its bounding rectangle); false: outside the clip */
	private boolean clipped(Rectangle2D bounds, Runnable draw) {
		if (clip == null) {
			draw.run();
			return true;
		}
		Rectangle2D cb = clip.getBounds2D();
		if (!cb.intersects(bounds) && !(bounds.getWidth() == 0 || bounds.getHeight() == 0) || cb.isEmpty()) {
			return false;
		}
		if (cb.contains(bounds)) {
			draw.run();
		} else {
			canvas.pushClip(cb.getX(), cb.getY(), cb.getWidth(), cb.getHeight());
			draw.run();
			canvas.popClip();
		}
		return true;
	}

	@Override
	public void fill(Shape s) {
		Color c = color();
		if (c == null || s == null) {
			return;
		}
		Shape device = tx.createTransformedShape(s);
		MapCanvas.Paint p = MapCanvas.Paint.fill(new Color(c.getRGB() & 0xffffff), alpha(c));
		p.evenOdd = device.getPathIterator(null).getWindingRule() == PathIterator.WIND_EVEN_ODD;
		clipped(device.getBounds2D(), () -> canvas.draw(path(device), p));
	}

	@Override
	public void draw(Shape s) {
		Color c = color();
		if (c == null || s == null) {
			return;
		}
		double scale = Math.sqrt(Math.abs(tx.getDeterminant()));
		boolean similar = Math.abs(tx.getScaleX() - tx.getScaleY()) < 1e-6 * scale && Math.abs(tx.getShearX() + tx.getShearY()) < 1e-6 * scale;
		if (stroke instanceof BasicStroke bs && similar) {
			Shape device = tx.createTransformedShape(s);
			MapCanvas.Paint p = MapCanvas.Paint.stroke(new Color(c.getRGB() & 0xffffff), Math.max(0.05, bs.getLineWidth() * scale), alpha(c));
			p.roundJoin = bs.getLineJoin() == BasicStroke.JOIN_ROUND;
			float[] d = bs.getDashArray();
			if (d != null) {
				double[] dd = new double[d.length];
				for (int i = 0; i < d.length; i++) {
					dd[i] = d[i] * scale;
				}
				p.dash = dd;
			}
			Rectangle2D b = device.getBounds2D();
			double hw = p.width / 2;
			clipped(new Rectangle2D.Double(b.getX() - hw, b.getY() - hw, b.getWidth() + 2 * hw, b.getHeight() + 2 * hw), () -> canvas.draw(path(device), p));
		} else {
			/* another stroke or a sheared transform: the outline of the stroke */
			fill(stroke.createStrokedShape(s));
		}
	}

	@Override
	public boolean drawImage(Image img, AffineTransform xform, ImageObserver obs) {
		if (img == null) {
			return true;
		}
		BufferedImage bi = argb(img);
		if (bi == null) {
			return false;
		}
		AffineTransform t = new AffineTransform(tx);
		if (xform != null) {
			t.concatenate(xform);
		}
		/* axis parallel (a rotated image as its bounding rectangle) */
		Rectangle2D r = t.createTransformedShape(new Rectangle2D.Double(0, 0, bi.getWidth(), bi.getHeight())).getBounds2D();
		int w = bi.getWidth(), h = bi.getHeight();
		int[] px = bi.getRGB(0, 0, w, h, null, 0, w);
		double a = opacity * (composite instanceof AlphaComposite ac ? ac.getAlpha() : 1);
		if (a < 1 || whiteTransparent) {
			for (int i = 0; i < px.length; i++) {
				int v = px[i];
				int al = (int) Math.round((v >>> 24) * a);
				if (whiteTransparent && (v >> 16 & 255) > 245 && (v >> 8 & 255) > 245 && (v & 255) > 245) {
					al = 0;
				}
				px[i] = (v & 0xffffff) | (al << 24);
			}
		}
		clipped(r, () -> {
			try {
				canvas.image(px, w, h, r.getX(), r.getY(), r.getWidth(), r.getHeight(), true);
			} catch (IOException e) {
				error = e;
			}
		});
		return true;
	}

	private static BufferedImage argb(Image img) {
		if (img instanceof BufferedImage b && b.getType() == BufferedImage.TYPE_INT_ARGB) {
			return b;
		}
		int w = img.getWidth(null), h = img.getHeight(null);
		if (w <= 0 || h <= 0) {
			return null;
		}
		BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = b.createGraphics();
		g.drawImage(img, 0, 0, null);
		g.dispose();
		return b;
	}

	/* ---------------------------------------------------------------- text as outlines */

	@Override
	public void drawString(String str, float x, float y) {
		if (str != null && !str.isEmpty()) {
			fill(font.createGlyphVector(getFontRenderContext(), str).getOutline(x, y));
		}
	}

	@Override
	public void drawString(String str, int x, int y) {
		drawString(str, (float) x, (float) y);
	}

	@Override
	public void drawString(AttributedCharacterIterator it, float x, float y) {
		if (it.getEndIndex() > it.getBeginIndex()) {
			fill(new TextLayout(it, getFontRenderContext()).getOutline(AffineTransform.getTranslateInstance(x, y)));
		}
	}

	@Override
	public void drawString(AttributedCharacterIterator it, int x, int y) {
		drawString(it, (float) x, (float) y);
	}

	@Override
	public void drawGlyphVector(GlyphVector g, float x, float y) {
		fill(g.getOutline(x, y));
	}

	/* ---------------------------------------------------------------- state */

	@Override
	public Graphics create() {
		return copy();
	}

	@Override
	public void dispose() {
	}

	@Override
	public void translate(int x, int y) {
		tx.translate(x, y);
	}

	@Override
	public void translate(double x, double y) {
		tx.translate(x, y);
	}

	@Override
	public void rotate(double theta) {
		tx.rotate(theta);
	}

	@Override
	public void rotate(double theta, double x, double y) {
		tx.rotate(theta, x, y);
	}

	@Override
	public void scale(double sx, double sy) {
		tx.scale(sx, sy);
	}

	@Override
	public void shear(double shx, double shy) {
		tx.shear(shx, shy);
	}

	@Override
	public void transform(AffineTransform t) {
		tx.concatenate(t);
	}

	@Override
	public void setTransform(AffineTransform t) {
		tx = new AffineTransform(t);
	}

	@Override
	public AffineTransform getTransform() {
		return new AffineTransform(tx);
	}

	@Override
	public void clip(Shape s) {
		if (s == null) {
			return;
		}
		Area a = new Area(tx.createTransformedShape(s));
		if (clip == null) {
			clip = a;
		} else {
			clip.intersect(a);
		}
	}

	@Override
	public void setClip(Shape s) {
		clip = s == null ? null : new Area(tx.createTransformedShape(s));
	}

	@Override
	public void setClip(int x, int y, int width, int height) {
		setClip(new Rectangle(x, y, width, height));
	}

	@Override
	public void clipRect(int x, int y, int width, int height) {
		clip(new Rectangle(x, y, width, height));
	}

	@Override
	public Shape getClip() {
		if (clip == null) {
			return null;
		}
		try {
			return tx.createInverse().createTransformedShape(clip);
		} catch (NoninvertibleTransformException e) {
			return null;
		}
	}

	@Override
	public Rectangle getClipBounds() {
		Shape c = getClip();
		return c == null ? null : c.getBounds();
	}

	@Override
	public void setPaint(Paint p) {
		if (p != null) {
			paint = p;
		}
	}

	@Override
	public Paint getPaint() {
		return paint;
	}

	@Override
	public void setColor(Color c) {
		if (c != null) {
			paint = c;
		}
	}

	@Override
	public Color getColor() {
		return paint instanceof Color c ? c : Color.black;
	}

	@Override
	public void setStroke(Stroke s) {
		if (s != null) {
			stroke = s;
		}
	}

	@Override
	public Stroke getStroke() {
		return stroke;
	}

	@Override
	public void setComposite(Composite c) {
		if (c != null) {
			composite = c;
		}
	}

	@Override
	public Composite getComposite() {
		return composite;
	}

	@Override
	public void setFont(Font f) {
		if (f != null) {
			font = f;
		}
	}

	@Override
	public Font getFont() {
		return font;
	}

	@Override
	public FontMetrics getFontMetrics(Font f) {
		return SCRATCH.getFontMetrics(f);
	}

	@Override
	public FontRenderContext getFontRenderContext() {
		return new FontRenderContext(null, true, true);
	}

	@Override
	public void setBackground(Color c) {
		background = c;
	}

	@Override
	public Color getBackground() {
		return background;
	}

	@Override
	public void setRenderingHint(RenderingHints.Key key, Object value) {
		if (value != null) {
			hints.put(key, value);
		}
	}

	@Override
	public Object getRenderingHint(RenderingHints.Key key) {
		return hints.get(key);
	}

	@Override
	public void setRenderingHints(Map<?, ?> h) {
		hints.clear();
		hints.putAll(h);
	}

	@Override
	public void addRenderingHints(Map<?, ?> h) {
		hints.putAll(h);
	}

	@Override
	public RenderingHints getRenderingHints() {
		return (RenderingHints) hints.clone();
	}

	@Override
	public GraphicsConfiguration getDeviceConfiguration() {
		return SCRATCH.getDeviceConfiguration();
	}

	@Override
	public boolean hit(Rectangle rect, Shape s, boolean onStroke) {
		return (onStroke ? stroke.createStrokedShape(s) : s).intersects(rect);
	}

	@Override
	public void setPaintMode() {
	}

	@Override
	public void setXORMode(Color c) {
	}

	/* ---------------------------------------------------------------- the simple shapes */

	@Override
	public void drawLine(int x1, int y1, int x2, int y2) {
		draw(new Line2D.Double(x1, y1, x2, y2));
	}

	@Override
	public void fillRect(int x, int y, int width, int height) {
		fill(new Rectangle(x, y, width, height));
	}

	@Override
	public void clearRect(int x, int y, int width, int height) {
		Paint p = paint;
		paint = background;
		fillRect(x, y, width, height);
		paint = p;
	}

	@Override
	public void drawRoundRect(int x, int y, int width, int height, int aw, int ah) {
		draw(new RoundRectangle2D.Double(x, y, width, height, aw, ah));
	}

	@Override
	public void fillRoundRect(int x, int y, int width, int height, int aw, int ah) {
		fill(new RoundRectangle2D.Double(x, y, width, height, aw, ah));
	}

	@Override
	public void drawOval(int x, int y, int width, int height) {
		draw(new Ellipse2D.Double(x, y, width, height));
	}

	@Override
	public void fillOval(int x, int y, int width, int height) {
		fill(new Ellipse2D.Double(x, y, width, height));
	}

	@Override
	public void drawArc(int x, int y, int width, int height, int start, int extent) {
		draw(new Arc2D.Double(x, y, width, height, start, extent, Arc2D.OPEN));
	}

	@Override
	public void fillArc(int x, int y, int width, int height, int start, int extent) {
		fill(new Arc2D.Double(x, y, width, height, start, extent, Arc2D.PIE));
	}

	@Override
	public void drawPolyline(int[] xs, int[] ys, int n) {
		java.awt.geom.Path2D.Double p = new java.awt.geom.Path2D.Double();
		for (int i = 0; i < n; i++) {
			if (i == 0) {
				p.moveTo(xs[i], ys[i]);
			} else {
				p.lineTo(xs[i], ys[i]);
			}
		}
		draw(p);
	}

	@Override
	public void drawPolygon(int[] xs, int[] ys, int n) {
		draw(new java.awt.Polygon(xs, ys, n));
	}

	@Override
	public void fillPolygon(int[] xs, int[] ys, int n) {
		fill(new java.awt.Polygon(xs, ys, n));
	}

	@Override
	public void copyArea(int x, int y, int width, int height, int dx, int dy) {
	}

	/* ---------------------------------------------------------------- images */

	@Override
	public boolean drawImage(Image img, int x, int y, ImageObserver o) {
		return drawImage(img, AffineTransform.getTranslateInstance(x, y), o);
	}

	@Override
	public boolean drawImage(Image img, int x, int y, int width, int height, ImageObserver o) {
		int w = img.getWidth(null), h = img.getHeight(null);
		if (w <= 0 || h <= 0) {
			return false;
		}
		AffineTransform t = AffineTransform.getTranslateInstance(x, y);
		t.scale((double) width / w, (double) height / h);
		return drawImage(img, t, o);
	}

	@Override
	public boolean drawImage(Image img, int x, int y, Color bg, ImageObserver o) {
		return drawImage(img, x, y, o);
	}

	@Override
	public boolean drawImage(Image img, int x, int y, int width, int height, Color bg, ImageObserver o) {
		return drawImage(img, x, y, width, height, o);
	}

	@Override
	public boolean drawImage(Image img, int dx1, int dy1, int dx2, int dy2, int sx1, int sy1, int sx2, int sy2, ImageObserver o) {
		BufferedImage b = argb(img);
		if (b == null || sx2 <= sx1 || sy2 <= sy1) {
			return false;
		}
		int sx = Math.max(0, sx1), sy = Math.max(0, sy1), sw = Math.min(b.getWidth(), sx2) - sx, sh = Math.min(b.getHeight(), sy2) - sy;
		if (sw <= 0 || sh <= 0) {
			return false;
		}
		return drawImage(b.getSubimage(sx, sy, sw, sh), dx1, dy1, dx2 - dx1, dy2 - dy1, o);
	}

	@Override
	public boolean drawImage(Image img, int dx1, int dy1, int dx2, int dy2, int sx1, int sy1, int sx2, int sy2, Color bg, ImageObserver o) {
		return drawImage(img, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, o);
	}

	@Override
	public void drawImage(BufferedImage img, BufferedImageOp op, int x, int y) {
		drawImage(op == null ? img : op.filter(img, null), x, y, null);
	}

	@Override
	public void drawRenderedImage(RenderedImage img, AffineTransform xform) {
		if (img instanceof BufferedImage b) {
			drawImage(b, xform, null);
		}
	}

	@Override
	public void drawRenderableImage(RenderableImage img, AffineTransform xform) {
		drawRenderedImage(img.createDefaultRendering(), xform);
	}
}
