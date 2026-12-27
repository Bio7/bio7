/*******************************************************************************
 * Copyright (c) 2007-2026 M. Austenfeld
 *
 * This program and the accompanying materials are made available under
 * the terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * Contributors:
 * Marcel Austenfeld - initial API and implementation
 *******************************************************************************/
package com.eco.bio7.worldwind;

import java.awt.Color;
import java.awt.Font;
import java.awt.geom.Rectangle2D;
import java.util.Locale;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;

import gov.nasa.worldwind.View;
import gov.nasa.worldwind.geom.Position;
import gov.nasa.worldwind.layers.AbstractLayer;
import gov.nasa.worldwind.pick.PickedObject;
import gov.nasa.worldwind.pick.PickedObjectList;
import gov.nasa.worldwind.render.DrawContext;
import gov.nasa.worldwind.render.OrderedRenderable;
import gov.nasa.worldwind.render.TextRenderer;
import gov.nasa.worldwind.util.OGLStackHandler;
import gov.nasa.worldwind.util.OGLTextRenderer;

/**
 * The coordinates at the lower left corner of the view: the position under the
 * cursor (latitude, longitude and the elevation) and the extent of the view
 * (west, south, east and north in degrees, the area of the globe on the screen).
 */
public class CoordinatesLayer extends AbstractLayer {

	private static final int FONT_SIZE = 12;
	private static final int MARGIN = 10;
	private static final int PADDING = 5;

	private double scale = 1;
	private Font font = new Font(Font.MONOSPACED, Font.PLAIN, FONT_SIZE);
	/* The extent is computed again only when the view or its size changed */
	private gov.nasa.worldwind.geom.Vec4 extentEye;
	private gov.nasa.worldwind.geom.Vec4 extentForward;
	private java.awt.Rectangle extentViewport;
	private double[] extent;
	private boolean wholeView;

	public CoordinatesLayer() {
		setName("Coordinates");
		setPickEnabled(false);
	}

	/** The scale of the font (e.g., 2 on a high DPI display). */
	public void setScale(double scale) {
		if (scale != this.scale) {
			this.scale = scale;
			font = new Font(Font.MONOSPACED, Font.PLAIN, (int) Math.round(FONT_SIZE * scale));
		}
	}

	@Override
	protected void doRender(DrawContext dc) {
		dc.addOrderedRenderable(new OrderedRenderable() {
			@Override
			public double getDistanceFromEye() {
				return 0;
			}

			@Override
			public void pick(DrawContext dc, java.awt.Point pickPoint) {
			}

			@Override
			public void render(DrawContext dc) {
				draw(dc);
			}
		});
	}

	private String[] lines(DrawContext dc) {
		String cursor = "Cursor: -";
		PickedObjectList picked = dc.getPickedObjects();
		PickedObject terrain = picked == null ? null : picked.getTerrainObject();
		if (terrain != null && terrain.getPosition() != null) {
			Position p = terrain.getPosition();
			cursor = String.format(Locale.ROOT, "Cursor: lat %s, lon %s, elev %.0f m", degrees(p.getLatitude().degrees, 'N', 'S'), degrees(p.getLongitude().degrees, 'E', 'W'),
					p.getElevation());
		}
		View view = dc.getView();
		java.awt.Rectangle viewport = view.getViewport();
		/* The eye and the direction (the state id of the view does not change with the zoom), the terrain is loaded later: also when unknown */
		gov.nasa.worldwind.geom.Vec4 eye = view.getEyePoint(), forward = view.getForwardVector();
		if (extent == null || eye == null || !eye.equals(extentEye) || forward == null || !forward.equals(extentForward) || !viewport.equals(extentViewport)) {
			extentEye = eye;
			extentForward = forward;
			extentViewport = new java.awt.Rectangle(viewport);
			extent = WorldWindView.screenArea(view);
			wholeView = extent != null;
			if (extent == null) {
				/* The globe does not fill the view (or across the date line): the visible part of the globe */
				gov.nasa.worldwind.geom.Sector s = dc.getVisibleSector();
				extent = s == null ? null : new double[] { s.getMinLongitude().degrees, s.getMinLatitude().degrees, s.getMaxLongitude().degrees, s.getMaxLatitude().degrees };
			}
		}
		String area = extent == null ? "View: -"
				: String.format(Locale.ROOT, "%s: W %.5f, S %.5f, E %.5f, N %.5f", wholeView ? "View" : "Visible globe", extent[0], extent[1], extent[2], extent[3]);
		return new String[] { cursor, area };
	}

	private static String degrees(double value, char positive, char negative) {
		return String.format(Locale.ROOT, "%.5f\u00b0%c", Math.abs(value), value < 0 ? negative : positive);
	}

	private void draw(DrawContext dc) {
		String[] lines = lines(dc);
		GL2 gl = dc.getGL().getGL2();
		java.awt.Rectangle viewport = dc.getView().getViewport();
		TextRenderer text = OGLTextRenderer.getOrCreateTextRenderer(dc.getTextRendererCache(), font);
		double width = 0, lineHeight = 0;
		for (String line : lines) {
			Rectangle2D b = text.getBounds(line);
			width = Math.max(width, b.getWidth());
			lineHeight = Math.max(lineHeight, b.getHeight());
		}
		int margin = (int) Math.round(MARGIN * scale), padding = (int) Math.round(PADDING * scale);
		int gap = (int) Math.round(lineHeight * 0.35);
		int boxW = (int) Math.ceil(width) + 2 * padding;
		int boxH = (int) Math.ceil(lineHeight * lines.length + gap * (lines.length - 1)) + 2 * padding;
		OGLStackHandler ogsh = new OGLStackHandler();
		try {
			ogsh.pushAttrib(gl, GL2.GL_TRANSFORM_BIT | GL2.GL_ENABLE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT);
			gl.glDisable(GL.GL_DEPTH_TEST);
			gl.glDisable(GL.GL_TEXTURE_2D);
			gl.glEnable(GL.GL_BLEND);
			gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
			ogsh.pushProjectionIdentity(gl);
			gl.glOrtho(0d, viewport.width, 0d, viewport.height, -1, 1);
			ogsh.pushModelviewIdentity(gl);
			/* A dark, transparent box behind the text */
			gl.glColor4d(0, 0, 0, 0.55);
			gl.glBegin(GL2.GL_QUADS);
			gl.glVertex2d(margin, margin);
			gl.glVertex2d(margin + boxW, margin);
			gl.glVertex2d(margin + boxW, margin + boxH);
			gl.glVertex2d(margin, margin + boxH);
			gl.glEnd();
			text.beginRendering(viewport.width, viewport.height);
			text.setColor(Color.WHITE);
			int y = margin + boxH - padding - (int) Math.round(lineHeight * 0.8);
			for (String line : lines) {
				text.draw(line, margin + padding, y);
				y -= (int) Math.round(lineHeight + gap);
			}
			text.endRendering();
		} finally {
			ogsh.pop(gl);
		}
	}

	@Override
	public String toString() {
		return getName();
	}
}
