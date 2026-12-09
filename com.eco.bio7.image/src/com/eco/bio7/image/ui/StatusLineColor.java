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

package com.eco.bio7.image.ui;

import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.action.StatusLineManager;
import org.eclipse.jface.action.SubContributionManager;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IViewSite;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;

import ij.CompositeImage;
import ij.IJ;
import ij.ImagePlus;

/**
 * Shows the image information (subtitle) of the ImageJ views in the status line, for a
 * composite image (mode "Composite") in the color of the selected channel, as the image
 * windows of ImageJ and SWTImageJ do.
 * <p>
 * The status line is shared by all parts of the workbench window: its original text color is
 * restored when another part becomes active or the image is no composite.
 */
final class StatusLineColor {

	/* The message label of the status line and its original color (theme) */
	private static CLabel label;
	private static Color original;
	private static boolean listening;

	private StatusLineColor() {
	}

	/** Sets the message of the status line of the view, colored for a composite image. */
	static void show(IViewSite site, String message, ImagePlus imp) {
		IStatusLineManager manager = site.getActionBars().getStatusLineManager();
		manager.setMessage(message);
		CLabel l = messageLabel(manager);
		if (l == null) {
			return;
		}
		if (label != l) {
			label = l;
			original = l.getForeground();
		}
		/* Only while an ImageJ view is active (an update can arrive later, e.g., from a macro) */
		IWorkbenchPart active = site.getPage() != null ? site.getPage().getActivePart() : null;
		boolean imageJ = active instanceof CanvasView || active instanceof CustomDetachedImageJView;
		Color c = imageJ ? channelColor(imp) : null;
		l.setForeground(c != null ? c : original);
		listen(site.getPage());
	}

	/** Restores the original text color of the status line. */
	static void reset() {
		if (label != null && !label.isDisposed()) {
			label.setForeground(original);
		}
	}

	/*
	 * The color of the selected channel of a composite image (mode "Composite"), or null for
	 * the default color: ImageJ returns black for grayscale and light channel colors. In the
	 * dark theme dark channel colors (e.g., blue) are lightened, in the light theme light
	 * channel colors (e.g., yellow) darkened, so the text stays readable.
	 */
	static Color channelColor(ImagePlus imp) {
		if (!(imp instanceof CompositeImage)) {
			return null;
		}
		CompositeImage ci = (CompositeImage) imp;
		if (ci.getMode() != IJ.COMPOSITE) {
			return null;
		}
		Color c = ci.getChannelColor();
		if (c == null) {
			return null;
		}
		RGB rgb = c.getRGB();
		if (rgb.red == 0 && rgb.green == 0 && rgb.blue == 0) {
			return null;
		}
		/*
		 * The lightness is changed in the OKLCH color space with the same hue (mixed with white,
		 * e.g., blue would look violet)!
		 */
		double lightness = toOklab(rgb)[0];
		if (com.eco.bio7.util.Util.isDarkTheme()) {
			if (lightness < DARK_MIN_LIGHTNESS) {
				rgb = withLightness(rgb, DARK_MIN_LIGHTNESS);
			}
		} else if (lightness > LIGHT_MAX_LIGHTNESS) {
			rgb = withLightness(rgb, LIGHT_MAX_LIGHTNESS);
		}
		return new Color(rgb);
	}

	/* The minimal OKLCH lightness of the text in the dark theme (e.g., blue: #76a2ff) */
	private static final double DARK_MIN_LIGHTNESS = 0.72;
	/* The maximal OKLCH lightness of the text in the light theme (e.g., yellow: #868600) */
	private static final double LIGHT_MAX_LIGHTNESS = 0.6;

	/*
	 * The color with the given OKLCH lightness and the same hue: the chroma is reduced until
	 * the color is in the sRGB gamut.
	 */
	static RGB withLightness(RGB rgb, double lightness) {
		double[] lab = toOklab(rgb);
		double hue = Math.atan2(lab[2], lab[1]);
		double low = 0, high = Math.hypot(lab[1], lab[2]);
		for (int i = 0; i < 30; i++) {
			double mid = (low + high) / 2;
			if (inGamut(toLinearRGB(lightness, mid * Math.cos(hue), mid * Math.sin(hue)))) {
				low = mid;
			} else {
				high = mid;
			}
		}
		double[] lin = toLinearRGB(lightness, low * Math.cos(hue), low * Math.sin(hue));
		return new RGB(toSRGB(lin[0]), toSRGB(lin[1]), toSRGB(lin[2]));
	}

	/* OKLab (L, a, b) of an sRGB color, see https://bottosson.github.io/posts/oklab/ */
	static double[] toOklab(RGB rgb) {
		double r = toLinear(rgb.red), g = toLinear(rgb.green), b = toLinear(rgb.blue);
		double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
		double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
		double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
		return new double[] { 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
				0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s };
	}

	private static double[] toLinearRGB(double lightness, double a, double b) {
		double l = lightness + 0.3963377774 * a + 0.2158037573 * b;
		double m = lightness - 0.1055613458 * a - 0.0638541728 * b;
		double s = lightness - 0.0894841775 * a - 1.2914855480 * b;
		l = l * l * l;
		m = m * m * m;
		s = s * s * s;
		return new double[] { 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
				-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s };
	}

	private static boolean inGamut(double[] lin) {
		for (double v : lin) {
			if (v < -1e-6 || v > 1 + 1e-6) {
				return false;
			}
		}
		return true;
	}

	private static double toLinear(int c) {
		double v = c / 255.0;
		return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
	}

	private static int toSRGB(double linear) {
		double v = Math.max(0, Math.min(1, linear));
		v = v <= 0.0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - 0.055;
		return (int) Math.round(v * 255);
	}

	/* The CLabel which displays the message of the status line, or null */
	private static CLabel messageLabel(IStatusLineManager manager) {
		IStatusLineManager m = manager;
		if (m instanceof SubContributionManager && ((SubContributionManager) m).getParent() instanceof IStatusLineManager) {
			m = (IStatusLineManager) ((SubContributionManager) m).getParent();
		}
		if (!(m instanceof StatusLineManager)) {
			return null;
		}
		Control control = ((StatusLineManager) m).getControl();
		if (!(control instanceof Composite) || control.isDisposed()) {
			return null;
		}
		for (Control child : ((Composite) control).getChildren()) {
			if (child instanceof CLabel) {
				return (CLabel) child;
			}
		}
		return null;
	}

	/* Restores the color when a part other than the ImageJ views becomes active */
	private static void listen(IWorkbenchPage page) {
		if (listening || page == null) {
			return;
		}
		listening = true;
		page.addPartListener(new IPartListener2() {
			@Override
			public void partActivated(IWorkbenchPartReference ref) {
				IWorkbenchPart part = ref.getPart(false);
				if (!(part instanceof CanvasView) && !(part instanceof CustomDetachedImageJView)) {
					reset();
				}
			}
		});
	}
}
