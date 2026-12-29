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

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

import ij.ImagePlus;
import ij.gui.ImageCanvas;
import ij.gui.ImageWindow;
import ij.gui.Roi;

/**
 * Zooming of a georeferenced image as in a GIS (with the public methods of the
 * canvas of SWTImageJ): to a map scale, around a place (e.g. the cursor with
 * the mouse wheel, any factor), to the selection, to the whole image and to a
 * position.
 */
final class GeoZoom {

	/*
	 * The size of a screen pixel for the map scale: the standard rendering pixel
	 * of OGC (0.28 mm, as in WMS and many GIS; the size of the pixels of the screen
	 * is not exactly known)
	 */
	static final double PIXEL_SIZE = 0.00028;

	/* The zoom factor of a step of the mouse wheel */
	private static final double WHEEL_STEP = 1.1;

	/** Zooming with the mouse wheel around the cursor (georeferenced images) */
	static volatile boolean wheelZoom;

	private static Listener wheelFilter;

	private GeoZoom() {
	}

	/**
	 * The map scale (the denominator, e.g. 25000 for 1 : 25 000) in the center of
	 * the view; NaN if not georeferenced or not in meters.
	 */
	static double scale(ImagePlus imp) {
		ImageCanvas ic = imp == null ? null : imp.getCanvas();
		GeoReference g = GeoReference.of(imp);
		if (ic == null || g == null || ic.isDisposed()) {
			return Double.NaN;
		}
		Rectangle view = ic.getClientArea();
		if (view.width <= 0 || view.height <= 0) {
			return Double.NaN;
		}
		double[] gp = GeoCanvas.groundPerPixel(g, GeoCanvas.viewport(ic), view.x + view.width / 2, view.y + view.height / 2);
		return gp[1] == 1 && gp[0] > 0 ? gp[0] / PIXEL_SIZE : Double.NaN;
	}

	/** Zooms to a map scale (the denominator) around the center of the view. */
	static void setScale(ImagePlus imp, double denominator) {
		double current = scale(imp);
		ImageCanvas ic = imp.getCanvas();
		if (!(current > 0) || !(denominator > 0) || ic == null) {
			return;
		}
		Rectangle v = ic.getClientArea();
		zoomAt(ic, current / denominator, v.x + v.width / 2, v.y + v.height / 2);
	}

	/** Zooms by a factor, the image point at the screen point stays in place. */
	static void zoomAt(ImageCanvas ic, double factor, int sx, int sy) {
		Rectangle v = ic.getClientArea();
		if (v.width <= 0 || v.height <= 0) {
			return;
		}
		double ox = ic.offScreenXD(sx), oy = ic.offScreenYD(sy);
		show(ic, ic.getMagnification() * factor, ox, oy, new org.eclipse.swt.graphics.Point(sx, sy));
	}

	/** Centers the view on an image position (the magnification is kept). */
	static void center(ImageCanvas ic, double ox, double oy) {
		show(ic, ic.getMagnification(), ox, oy, null);
	}

	/** Shows the selection (with a margin) or the whole image without selection. */
	static void zoomToSelection(ImageCanvas ic) {
		ImagePlus imp = ic.getImage();
		Roi roi = imp.getRoi();
		if (roi == null) {
			fullExtent(ic);
			return;
		}
		zoomTo(ic, roi.getFloatPolygon().getFloatBounds());
	}

	/** Shows a rectangle of the image (image pixels) with a margin. */
	static void zoomTo(ImageCanvas ic, java.awt.geom.Rectangle2D b) {
		Rectangle area = area(ic);
		if (area == null) {
			return;
		}
		/* A margin of 10% (at least 10 pixels for points) */
		double w = Math.max(10, b.getWidth() * 1.2), h = Math.max(10, b.getHeight() * 1.2);
		double mag = Math.min(area.width / w, area.height / h);
		show(ic, mag, b.getCenterX(), b.getCenterY(), null);
	}

	/** Shows the whole image. */
	static void fullExtent(ImageCanvas ic) {
		ic.fitToWindow();
		ic.repaint();
	}

	/**
	 * The magnification and the visible area: the image point (ox, oy) at the
	 * point of the canvas (before a change of its size; the canvas is moved when it
	 * grows), else in the center. Below the magnification of the whole image the
	 * whole image is shown.
	 */
	private static void show(ImageCanvas ic, double mag, double ox, double oy, org.eclipse.swt.graphics.Point at) {
		ImagePlus imp = ic.getImage();
		Rectangle area = area(ic);
		if (area == null || !(mag > 0)) {
			return;
		}
		int iw = imp.getWidth(), ih = imp.getHeight();
		double fit = Math.min(area.width / (double) iw, area.height / (double) ih);
		if (mag <= fit * 1.0001) {
			fullExtent(ic);
			return;
		}
		mag = Math.min(mag, ic.getMaxMagnification());
		/* The canvas: the area of the window, smaller if the image is smaller */
		int cw = (int) Math.min(area.width, Math.round(iw * mag)), ch = (int) Math.min(area.height, Math.round(ih * mag));
		org.eclipse.swt.graphics.Point size = ic.getSize(), before = ic.getLocation();
		if (size.x != cw || size.y != ch) {
			ImageWindow win = imp.getWindow();
			ic.setSize(cw, ch);
			win.scResizeEvent(cw, ch);
		}
		org.eclipse.swt.graphics.Point after = ic.getLocation();
		/* The place of the point in the canvas now */
		double ax = at == null ? cw / 2.0 : at.x + before.x - after.x, ay = at == null ? ch / 2.0 : at.y + before.y - after.y;
		double w = cw / mag, h = ch / mag;
		int sw = (int) Math.min(iw, Math.ceil(w)), sh = (int) Math.min(ih, Math.ceil(h));
		int x = (int) Math.round(ox - ax / mag), y = (int) Math.round(oy - ay / mag);
		/* setSourceRect keeps the area inside of the image */
		ic.setSourceRect(new Rectangle(x, y, sw, sh));
		ic.setMagnification(mag);
		ic.repaint();
	}

	/* The area of the window of the image (the maximal size of the canvas) */
	private static Rectangle area(ImageCanvas ic) {
		ImagePlus imp = ic.getImage();
		ImageWindow win = imp == null ? null : imp.getWindow();
		if (win == null || win.parentComposite == null || win.parentComposite.isDisposed()) {
			return null;
		}
		Rectangle a = win.parentComposite.getClientArea();
		return a.width > 0 && a.height > 0 ? a : null;
	}

	/**
	 * Installs (or removes) the filter of the mouse wheel: on the canvas of a
	 * georeferenced image the wheel zooms around the cursor (instead of
	 * scrolling) while {@link #wheelZoom} is set.
	 */
	static void installWheel(Display d, boolean install) {
		if (install && wheelFilter == null) {
			wheelFilter = GeoZoom::wheel;
			d.addFilter(SWT.MouseVerticalWheel, wheelFilter);
		} else if (!install && wheelFilter != null) {
			d.removeFilter(SWT.MouseVerticalWheel, wheelFilter);
			wheelFilter = null;
		}
	}

	private static void wheel(Event e) {
		if (!wheelZoom || !(e.widget instanceof ImageCanvas ic) || ic.isDisposed()) {
			return;
		}
		ImagePlus imp = ic.getImage();
		if (imp == null || GeoReference.of(imp) == null) {
			return;
		}
		/*
		 * A trackpad with the smooth zoom: two fingers move the view (in all
		 * directions), the pinch zooms
		 */
		if (ImageCanvas.smoothZoom && ImageCanvas.isTrackpadScroll()) {
			return;
		}
		/*
		 * With the smooth zoom of the canvas: soft, with the precise deltas of a
		 * trackpad, up (away from the user) zooms in
		 */
		if (ic.zoomByWheel(e, true)) {
			return;
		}
		if (e.count == 0) {
			return;
		}
		/* Up (away from the user) zooms in; fast wheels and trackpads are limited */
		int count = Math.max(-10, Math.min(10, e.count));
		zoomAt(ic, Math.pow(WHEEL_STEP, count), e.x, e.y);
		/* Not to the canvas (no scrolling by ImageJ) */
		e.type = SWT.None;
		e.doit = false;
	}
}
