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

package com.eco.bio7.util;

import java.util.Map;
import java.util.WeakHashMap;

import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Pattern;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;

/**
 * The style of the push buttons in the Bio7 views: native, soft raised, tinted
 * raised (with the color of the icon), glass, milk glass or modern (flat). The
 * buttons stay native SWT buttons (keyboard, accessibility, tooltips), only their
 * look is painted. A change is applied after a restart.
 */
public final class ButtonStyle {

	/** Preference key: the button style. */
	public static final String STYLE = "BUTTON_STYLE";
	/** The button style of the active custom theme (empty: the button style of the preferences). */
	public static final String THEME_STYLE = "BUTTON_STYLE_THEME";

	public static final String NATIVE = "native";
	public static final String SOFT = "soft";
	public static final String TINTED = "tinted";
	public static final String GLASS = "glass";
	public static final String MILK = "milk";
	public static final String MODERN = "modern";

	/** The styles and their names for the preferences. */
	public static final String[][] STYLES = { { "Native", NATIVE }, { "Soft raised", SOFT }, { "Tinted raised (color of the icon)", TINTED },
			{ "Glass", GLASS }, { "Milk glass", MILK }, { "Modern (flat)", MODERN } };
	private static final String KEY = "com.eco.bio7.buttonstyle";
	private static final RGB WHITE = new RGB(255, 255, 255);
	private static final Map<Image, RGB> TINTS = new WeakHashMap<>();

	private static String sessionStyle;

	/* The state of a styled button! */
	private static final class State {
		boolean hover;
		boolean pressed;
	}

	private ButtonStyle() {
	}

	/** The button style of the preferences. */
	public static String getPreferenceStyle() {
		/* The style of the active custom theme */
		String theme = IconColors.getPreferenceStore().getString(THEME_STYLE);
		if (isStyle(theme) && !NATIVE.equals(theme)) {
			return theme;
		}
		String s = IconColors.getPreferenceStore().getString(STYLE);
		return isStyle(s) ? s : NATIVE;
	}

	/** True if the value is one of the button styles (see STYLES). */
	public static boolean isStyle(String value) {
		for (String[] st : STYLES) {
			if (st[1].equals(value)) {
				return true;
			}
		}
		return false;
	}

	/** The button style of this session. */
	public static synchronized String getStyle() {
		if (sessionStyle == null) {
			try {
				sessionStyle = getPreferenceStyle();
			} catch (RuntimeException e) {
				sessionStyle = NATIVE;
			}
		}
		return sessionStyle;
	}

	/** True if the buttons are not changed (native style). */
	public static boolean isNative() {
		return NATIVE.equals(getStyle());
	}

	/**
	 * Styles the push and toggle buttons of the Bio7 views of a workbench window: the views
	 * which are open and the views which are opened or shown later.
	 */
	public static void install(IWorkbenchWindow window) {
		if (window == null || isNative()) {
			return;
		}
		installFilter(window.getShell() == null ? null : window.getShell().getDisplay());
		IWorkbenchPage page = window.getActivePage();
		if (page != null) {
			for (IViewReference ref : page.getViewReferences()) {
				later(ref);
			}
		}
		window.getPartService().addPartListener(new IPartListener2() {
			@Override
			public void partOpened(IWorkbenchPartReference ref) {
				later(ref);
			}

			@Override
			public void partVisible(IWorkbenchPartReference ref) {
				later(ref);
			}
		});
	}

	/* The views of Bio7! */
	private static boolean isBio7View(String id) {
		return id != null && id.startsWith("com.eco.bio7");
	}

	/* After the part was created (its controls exist)! */
	private static void later(IWorkbenchPartReference ref) {
		if (!(ref instanceof IViewReference) || !isBio7View(ref.getId())) {
			return;
		}
		Display display = Display.getCurrent();
		if (display == null) {
			return;
		}
		display.asyncExec(() -> {
			try {
				IWorkbenchPart part = ref.getPart(false);
				if (part == null) {
					return;
				}
				MPart mpart = part.getSite().getService(MPart.class);
				Object widget = mpart == null ? null : mpart.getWidget();
				if (widget instanceof Composite c && !c.isDisposed()) {
					apply(c);
				}
			} catch (RuntimeException e) {
				/* The view keeps its native buttons */
			}
		});
	}

	/** Styles all push and toggle buttons below the composite (once per button). */
	public static void apply(Composite root) {
		if (root == null || root.isDisposed() || isNative()) {
			return;
		}
		boolean[] changed = { false };
		walk(root, changed);
		if (changed[0]) {
			root.layout(true, true);
		}
	}

	private static void walk(Composite parent, boolean[] changed) {
		for (Control c : parent.getChildren()) {
			if (c instanceof Button b && styleable(b)) {
				changed[0] |= style(b);
			} else if (c instanceof Composite comp) {
				walk(comp, changed);
			}
		}
	}

	/* Push and toggle buttons which are not styled yet! */
	private static boolean styleable(Button b) {
		return (b.getStyle() & (SWT.PUSH | SWT.TOGGLE)) != 0 && b.getData(KEY) == null;
	}

	/* The element id of the part which contains the control (E4 stores the part in the data of its composite) */
	private static boolean inBio7View(Control c) {
		for (Control p = c; p != null; p = p.getParent()) {
			if (p.getData("modelElement") instanceof MPart part) {
				return isBio7View(part.getElementId());
			}
		}
		return false;
	}

	private static boolean filterInstalled;

	/* Buttons which are created after the view was shown (e.g., in pages which are built later)
	 * are styled when they get their first size! */
	private static void installFilter(Display display) {
		if (filterInstalled || display == null) {
			return;
		}
		filterInstalled = true;
		display.addFilter(SWT.Resize, e -> {
			if (e.widget instanceof Button b && !b.isDisposed() && styleable(b) && inBio7View(b)) {
				style(b);
			}
		});
	}

	/* Styles one button, returns true if the layout was changed! */
	private static boolean style(Button b) {
		State state = new State();
		b.setData(KEY, state);
		if (NATIVE.equals(getStyle())) {
			return false;
		}
		b.addListener(SWT.MouseEnter, e -> {
			state.hover = true;
			b.redraw();
		});
		b.addListener(SWT.MouseExit, e -> {
			state.hover = false;
			state.pressed = false;
			b.redraw();
		});
		b.addListener(SWT.MouseDown, e -> {
			if (e.button == 1) {
				state.pressed = true;
				b.redraw();
			}
		});
		b.addListener(SWT.MouseUp, e -> {
			state.pressed = false;
			b.redraw();
		});
		b.addListener(SWT.Selection, e -> {
			state.pressed = false;
			if (!b.isDisposed()) {
				b.redraw();
			}
		});
		b.addListener(SWT.FocusIn, e -> b.redraw());
		b.addListener(SWT.FocusOut, e -> b.redraw());
		b.addListener(SWT.Paint, e -> paintButton(b, state, e));
		b.redraw();
		return false;
	}

	private static void paintButton(Button b, State state, Event e) {
		GC gc = e.gc;
		Point s = b.getSize();
		Color bg = background(b);
		gc.setBackground(bg);
		gc.fillRectangle(0, 0, s.x, s.y);
		Image image = b.getImage();
		/* A selected toggle button is drawn pressed */
		boolean pressed = state.pressed || ((b.getStyle() & SWT.TOGGLE) != 0 && b.getSelection());
		/* Only the tinted style takes the color of the icon (the other styles stay neutral) */
		String style = getStyle();
		paint(gc, 0, 0, s.x, s.y, style, TINTED.equals(style) ? tint(b.getImage()) : null, image, label(b.getText()), state.hover, pressed, b.isEnabled(),
				b.isFocusControl(), Util.isDarkTheme(), bg.getRGB());
	}

	/* The color which is seen behind the button. macOS: the theme paints the box of a
	 * group (the fill is stored in the group), the group itself keeps the system color! */
	private static Color background(Button b) {
		for (Composite p = b.getParent(); p != null; p = p.getParent()) {
			if (p instanceof org.eclipse.swt.widgets.Group && p.getData(GROUP_FILL) instanceof Color fill && !fill.isDisposed()) {
				return fill;
			}
			if (p instanceof org.eclipse.swt.widgets.Group || ownBackground(p)) {
				break;
			}
		}
		return b.getParent().getBackground();
	}

	private static final String GROUP_FILL = "bio7.themes.groupFill";

	/* A composite with an own background color (it covers the box of a group around it) */
	private static boolean ownBackground(Control c) {
		try {
			java.lang.reflect.Field field = Control.class.getDeclaredField("background");
			field.setAccessible(true);
			return field.get(c) != null;
		} catch (ReflectiveOperationException | RuntimeException e) {
			return false;
		}
	}

	/* The text without mnemonics and the spaces which aligned the native text! */
	private static String label(String text) {
		if (text == null) {
			return "";
		}
		return text.replace("&&", "\u0000").replace("&", "").replace('\u0000', '&').strip();
	}

	/**
	 * The main color of an icon (the mean of its saturated pixels) or null for
	 * an icon without color.
	 */
	public static RGB tint(Image image) {
		if (image == null || image.isDisposed()) {
			return null;
		}
		synchronized (TINTS) {
			if (TINTS.containsKey(image)) {
				return TINTS.get(image);
			}
		}
		RGB result = null;
		try {
			ImageData d = image.getImageData(100);
			long r = 0, g = 0, bl = 0, n = 0;
			for (int y = 0; y < d.height; y++) {
				for (int x = 0; x < d.width; x++) {
					int alpha = d.getAlpha(x, y);
					if (alpha < 128 && (d.alphaData != null || d.transparentPixel >= 0 || d.maskData != null)) {
						continue;
					}
					RGB c = d.palette.getRGB(d.getPixel(x, y));
					float[] hsb = c.getHSB();
					if (hsb[1] > 0.3f && hsb[2] > 0.25f) {
						r += c.red;
						g += c.green;
						bl += c.blue;
						n++;
					}
				}
			}
			if (n >= 4) {
				result = new RGB((int) (r / n), (int) (g / n), (int) (bl / n));
			}
		} catch (RuntimeException ex) {
			result = null;
		}
		synchronized (TINTS) {
			TINTS.put(image, result);
		}
		return result;
	}

	private static RGB mix(RGB c, double amount, RGB base) {
		return new RGB((int) Math.round(base.red + (c.red - base.red) * amount), (int) Math.round(base.green + (c.green - base.green) * amount),
				(int) Math.round(base.blue + (c.blue - base.blue) * amount));
	}

	private static RGB rgb(int v) {
		return new RGB((v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF);
	}

	/**
	 * Paints a button: the background of the style and the image and text
	 * (centered, left if they don't fit).
	 */
	public static void paint(GC gc, int x0, int y0, int w, int h, String style, RGB tint, Image image, String text, boolean hover,
			boolean pressed, boolean enabled, boolean focus, boolean dark) {
		paint(gc, x0, y0, w, h, style, tint, image, text, hover, pressed, enabled, focus, dark, null);
	}

	/* The button colors of a custom theme (null: the colors of the style on the background) */
	private static volatile RGB themeButton, themeText;

	/**
	 * Sets the button color and the button text color of the theme (null: the
	 * default themes). All styles are painted in the button color of the theme.
	 */
	public static void setThemeColors(RGB button, RGB text) {
		if (java.util.Objects.equals(button, themeButton) && java.util.Objects.equals(text, themeText)) {
			return;
		}
		themeButton = button;
		themeText = text;
		Display display = Display.getCurrent();
		if (display != null) {
			for (org.eclipse.swt.widgets.Shell shell : display.getShells()) {
				shell.redraw(0, 0, shell.getSize().x, shell.getSize().y, true);
			}
		}
	}

	/* The backgrounds the colors of the styles were made for (see onBackground) */
	private static final RGB REFERENCE_LIGHT = rgb(0xececec), REFERENCE_DARK = rgb(0x2f3339);

	/* A color of a style moved to the background of the theme (the button is a raised part of the theme) */
	private static RGB onBackground(RGB c, RGB background, boolean dark) {
		if (c == null || background == null) {
			return c;
		}
		RGB ref = dark ? REFERENCE_DARK : REFERENCE_LIGHT;
		return new RGB(clamp(c.red + background.red - ref.red), clamp(c.green + background.green - ref.green),
				clamp(c.blue + background.blue - ref.blue));
	}

	private static double luminance(RGB c) {
		return 0.299 * c.red + 0.587 * c.green + 0.114 * c.blue;
	}

	private static RGB lighter(RGB c, int d) {
		return new RGB(clamp(c.red + d), clamp(c.green + d), clamp(c.blue + d));
	}

	private static int clamp(int v) {
		return Math.max(0, Math.min(255, v));
	}

	/**
	 * Paints a button like {@link #paint(GC, int, int, int, int, String, RGB, Image, String, boolean, boolean, boolean, boolean, boolean)}
	 * with the colors of the style moved to the background of the theme behind the button (null: the default colors).
	 */
	public static void paint(GC gc, int x0, int y0, int w, int h, String style, RGB tint, Image image, String text, boolean hover,
			boolean pressed, boolean enabled, boolean focus, boolean dark, RGB background) {
		Display display = gc.getDevice() instanceof Display d ? d : Display.getCurrent();
		gc.setAntialias(SWT.ON);
		gc.setAdvanced(true);
		RGB button = themeButton;
		if (button != null) {
			/* A custom theme: every style in the button color of the theme (not the icon color) */
			background = button;
			tint = button;
		}
		if (tint == null) {
			tint = dark ? rgb(0x9aa0a8) : rgb(0x8a9099);
		}
		boolean flat = MODERN.equals(style);
		int x = x0 + 1, y = y0 + 1, bw = w - 2, bh = h - (flat ? 2 : 3);
		int arc = Math.min(bh, flat ? 20 : 14);
		RGB top, bottom, border;
		switch (style) {
		case TINTED -> {
			if (dark) {
				RGB a = rgb(0x2e3237), b = rgb(0x25282c);
				top = mix(tint, pressed ? 0.16 : hover ? 0.34 : 0.28, a);
				bottom = mix(tint, pressed ? 0.26 : hover ? 0.18 : 0.14, b);
				border = mix(tint, 0.40, rgb(0x111111));
			} else {
				top = mix(tint, pressed ? 0.24 : hover ? 0.05 : 0.08, WHITE);
				bottom = mix(tint, pressed ? 0.12 : hover ? 0.16 : 0.20, WHITE);
				border = mix(tint, 0.45, WHITE);
			}
		}
		case GLASS -> {
			/* Colored glass: lighter at the top, the full tint below the reflection */
			if (dark) {
				top = mix(tint, pressed ? 0.42 : hover ? 0.40 : 0.32, rgb(0x34373c));
				bottom = mix(tint, pressed ? 0.45 : hover ? 0.62 : 0.55, rgb(0x15171a));
				border = mix(tint, 0.30, rgb(0x000000));
			} else {
				top = mix(tint, pressed ? 0.42 : hover ? 0.20 : 0.26, WHITE);
				bottom = mix(tint, pressed ? 0.58 : hover ? 0.44 : 0.50, WHITE);
				border = mix(tint, 0.70, rgb(0x303030));
			}
		}
		case MILK -> {
			/* Opal glass: milky and opaque, a trace of the icon color */
			if (dark) {
				top = mix(tint, pressed ? 0.14 : hover ? 0.12 : 0.06, rgb(pressed ? 0x44474c : 0x5a5d62));
				bottom = mix(tint, pressed ? 0.10 : hover ? 0.16 : 0.10, rgb(0x3c3f44));
				border = rgb(0x1c1e21);
			} else {
				top = mix(tint, pressed ? 0.10 : hover ? 0.04 : 0.02, rgb(pressed ? 0xeeeeec : 0xfdfdfc));
				bottom = mix(tint, pressed ? 0.08 : hover ? 0.16 : 0.10, rgb(0xe7e9ea));
				border = mix(tint, 0.18, rgb(0xbfc4c9));
			}
		}
		case MODERN -> {
			RGB base = dark ? rgb(0x2a2a2a) : WHITE;
			double a = dark ? (pressed ? 0.35 : hover ? 0.25 : 0.15) : (pressed ? 0.27 : hover ? 0.17 : 0.09);
			top = mix(tint, a, base);
			bottom = top;
			border = null;
		}
		default -> {
			if (dark) {
				top = rgb(pressed ? 0x2f3338 : hover ? 0x4b5058 : 0x454a51);
				bottom = rgb(pressed ? 0x3b4046 : hover ? 0x383c42 : 0x33373d);
				border = rgb(0x141618);
			} else {
				top = rgb(pressed ? 0xe6e9ec : hover ? 0xffffff : 0xffffff);
				bottom = rgb(pressed ? 0xf4f5f6 : hover ? 0xeef1f3 : 0xe8ebee);
				border = rgb(0xc3c9cf);
			}
		}
		}
		if (background != null) {
			top = onBackground(top, background, dark);
			bottom = onBackground(bottom, background, dark);
			border = onBackground(border, background, dark);
			/* The brightness of the button: the background of the theme, a little lighter (raised) */
			int lift = button != null ? 0 : flat ? (dark ? 8 : 4) : (dark ? 14 : 8);
			int d = (int) Math.round(luminance(background) + lift - (luminance(top) + luminance(bottom)) / 2);
			if (GLASS.equals(style) && !dark && button == null) {
				/* The light glass keeps its color (not moved to the brightness of the background) */
				d = 0;
			}
			top = lighter(top, d);
			bottom = lighter(bottom, d);
			border = border == null ? null : lighter(border, d);
		}
		/* The shadow below the raised styles */
		if (!flat && !pressed) {
			gc.setBackground(new Color(display, 0, 0, 0));
			if (GLASS.equals(style) || MILK.equals(style)) {
				/* A softer, deeper shadow below the glass */
				gc.setAlpha(dark ? 70 : 22);
				gc.fillRoundRectangle(x - 1, y + 1, bw + 2, bh + 2, arc + 2, arc + 2);
			}
			gc.setAlpha(dark ? 120 : 40);
			gc.fillRoundRectangle(x, y + 1, bw, bh + 1, arc, arc);
			gc.setAlpha(255);
		}
		Pattern fill = new Pattern(display, x, y, x, y + bh, new Color(display, top), new Color(display, bottom));
		gc.setBackgroundPattern(fill);
		gc.fillRoundRectangle(x, y, bw, bh, arc, arc);
		gc.setBackgroundPattern(null);
		fill.dispose();
		if (MILK.equals(style)) {
			milk(gc, display, x, y, bw, bh, arc, tint, hover, pressed, dark);
		}
		if (GLASS.equals(style)) {
			glass(gc, display, x, y, bw, bh, arc, tint, hover, pressed, dark);
		}
		if (border != null) {
			gc.setForeground(new Color(display, border));
			gc.drawRoundRectangle(x, y, bw - 1, bh - 1, arc, arc);
			if (!pressed && !GLASS.equals(style) && !MILK.equals(style)) {
				/* The light edge at the top */
				gc.setForeground(new Color(display, 255, 255, 255));
				gc.setAlpha(dark ? 25 : 255);
				gc.drawLine(x + arc / 2, y + 1, x + bw - arc / 2 - 1, y + 1);
				gc.setAlpha(255);
			}
		}
		if (focus) {
			gc.setForeground(display.getSystemColor(SWT.COLOR_LIST_SELECTION));
			gc.setLineWidth(2);
			gc.drawRoundRectangle(x + 1, y + 1, bw - 3, bh - 3, arc, arc);
			gc.setLineWidth(1);
		}
		/* The image and the text */
		int dy = pressed && !flat ? 1 : 0;
		int iw = image == null ? 0 : image.getBounds().width, ih = image == null ? 0 : image.getBounds().height;
		Point ts = text.isEmpty() ? new Point(0, 0) : gc.textExtent(text, SWT.DRAW_TRANSPARENT);
		int gap = iw > 0 && ts.x > 0 ? 6 : 0;
		int imageX, textX;
		if (iw > 0 && ts.x > 0) {
			/* Icon and text: the icon at the left (the icons of buttons in a column are aligned), the text centered */
			imageX = x + 8;
			textX = Math.max(imageX + iw + gap, x + (bw - ts.x) / 2);
		} else {
			int total = iw + ts.x;
			imageX = total > bw - 12 ? x + 6 : x + (bw - total) / 2;
			textX = imageX + iw;
		}
		if (!enabled) {
			gc.setAlpha(110);
		}
		if (image != null) {
			gc.drawImage(image, imageX, y + (bh - ih) / 2 + dy);
		}
		if (ts.x > 0) {
			RGB ink = themeText != null ? themeText : dark ? rgb(0xe6e6e6) : rgb(0x1d1d1d);
			gc.setForeground(new Color(display, ink));
			gc.drawText(text, textX, y + (bh - ts.y) / 2 + dy, SWT.DRAW_TRANSPARENT);
		}
		gc.setAlpha(255);
	}

	/* The light in the milk glass: diffuse from the top (no sharp reflection), a soft glow of the icon color at the bottom, a satin edge! */
	private static void milk(GC gc, Display display, int x, int y, int bw, int bh, int arc, RGB tint, boolean hover, boolean pressed, boolean dark) {
		Color white = new Color(display, 255, 255, 255);
		Color glowColor = new Color(display, tint);
		/* Row by row in the shape of the button (smooth, without the end edge of a gradient) */
		org.eclipse.swt.graphics.Path shape = new org.eclipse.swt.graphics.Path(display);
		roundRect(shape, x + 1, y + 1, bw - 2, bh - 2, arc - 1);
		gc.setClipping(shape);
		int lightTop = dark ? (pressed ? 20 : 60) : (pressed ? 90 : 225);
		int glowBottom = dark ? (hover ? 95 : 65) : (hover ? 80 : 50);
		int lh = bh * 3 / 5, gh = bh / 3;
		for (int r = 0; r < bh - 2; r++) {
			/* The diffuse light from the top (eased out) */
			double t = 1.0 - Math.min(1.0, r / (double) lh);
			int la = (int) Math.round(lightTop * t * t);
			if (la > 0) {
				gc.setForeground(white);
				gc.setAlpha(la);
				gc.drawLine(x, y + 1 + r, x + bw, y + 1 + r);
			}
			/* The glow of the icon color in the milk (eased in) */
			double u = (r - (bh - 2 - gh)) / (double) gh;
			if (u > 0) {
				gc.setForeground(glowColor);
				gc.setAlpha((int) Math.round(glowBottom * u * u));
				gc.drawLine(x, y + 1 + r, x + bw, y + 1 + r);
			}
		}
		gc.setAlpha(255);
		gc.setClipping((org.eclipse.swt.graphics.Rectangle) null);
		shape.dispose();
		/* The satin edge inside */
		gc.setForeground(white);
		gc.setAlpha(dark ? 35 : 200);
		gc.drawRoundRectangle(x + 1, y + 1, bw - 3, bh - 3, Math.max(2, arc - 2), Math.max(2, arc - 2));
		gc.setAlpha(255);
	}

	/* A rounded rectangle as a path! */
	private static void roundRect(org.eclipse.swt.graphics.Path p, int x, int y, int w, int h, int arc) {
		float r = Math.min(arc, Math.min(w, h)) / 2f;
		p.moveTo(x + r, y);
		p.lineTo(x + w - r, y);
		p.addArc(x + w - 2 * r, y, 2 * r, 2 * r, 90, -90);
		p.lineTo(x + w, y + h - r);
		p.addArc(x + w - 2 * r, y + h - 2 * r, 2 * r, 2 * r, 0, -90);
		p.lineTo(x + r, y + h);
		p.addArc(x, y + h - 2 * r, 2 * r, 2 * r, 270, -90);
		p.lineTo(x, y + r);
		p.addArc(x, y, 2 * r, 2 * r, 180, -90);
		p.close();
	}

	/* The light of the glass: a bright caustic at the bottom edge, a reflection with a sharp lower edge on the upper half and a light inner edge! */
	private static void glass(GC gc, Display display, int x, int y, int bw, int bh, int arc, RGB tint, boolean hover, boolean pressed, boolean dark) {
		Color white = new Color(display, 255, 255, 255);
		/* The caustic: the light which goes through the glass and brightens the bottom */
		Color glowColor = new Color(display, mix(tint, dark ? 0.75 : 0.30, WHITE));
		int gh = bh * 2 / 5;
		Pattern glow = new Pattern(display, x, y + bh - gh, x, y + bh - 1, glowColor, 0, glowColor, dark ? (hover ? 190 : 150) : (hover ? 235 : 205));
		gc.setBackgroundPattern(glow);
		gc.fillRoundRectangle(x + 1, y + bh - gh, bw - 2, gh - 1, arc, arc);
		gc.setBackgroundPattern(null);
		glow.dispose();
		/* The reflection: an inset band over the upper half, bright at the top, with a sharp lower edge */
		int ghh = Math.max(4, bh / 2 - 1);
		Pattern gloss = new Pattern(display, x, y + 1, x, y + 1 + ghh, white, dark ? (pressed ? 50 : 120) : (pressed ? 120 : 245), white,
				dark ? 18 : (pressed ? 40 : 95));
		gc.setBackgroundPattern(gloss);
		int ga = Math.max(4, arc - 4);
		gc.fillRoundRectangle(x + 2, y + 1, bw - 4, ghh, ga, ga);
		gc.setBackgroundPattern(null);
		gloss.dispose();
		/* The light inner edge of the glass */
		gc.setForeground(white);
		gc.setAlpha(dark ? 45 : 160);
		gc.drawRoundRectangle(x + 1, y + 1, bw - 3, bh - 3, Math.max(2, arc - 2), Math.max(2, arc - 2));
		gc.setAlpha(255);
	}

	/** The preference store with the button style (defaults are set). */
	public static IPreferenceStore store() {
		return IconColors.getPreferenceStore();
	}
}
