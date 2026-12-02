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
package com.eco.bio7.rcp;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.Platform;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.handlers.IHandlerService;
import org.osgi.framework.Bundle;
import org.osgi.framework.Version;

import com.eco.bio7.collection.BrowserUtil;

/**
 * The About dialog of Bio7: the start screen image, the version, links (website,
 * manual, source code, releases) and the system (Java, Eclipse, operating
 * system). Drawn on one canvas in the colors of the start screen (also with a
 * dark theme). Esc or Return closes it.
 */
public final class AboutDialog {

	/* The size of the start screen image */
	private static final int WIDTH = 700;
	private static final int IMAGE_HEIGHT = 420;
	/* The left edge of the text (the axis of the chart of the image) */
	private static final int LEFT = 86;

	private final Shell shell;
	private final Canvas canvas;
	private final Image image;
	private final Color background;
	private final Color dark;
	private final Color gray;
	private final Color green;
	private final Color line;
	private final Font title;
	private final Font normal;
	private final Font small;
	private final Font button;
	private final List<Area> areas = new ArrayList<>();
	private Area hover;

	/* The kinds of clickable areas */
	private enum Kind {
		LINK, SMALL_LINK, BUTTON
	}

	/* A clickable area */
	private record Area(Rectangle bounds, String text, Runnable action, Kind kind) {
	}

	/* Copy Info was clicked: shown as "Copied" for a moment */
	private boolean copied;

	/** Opens the About dialog over the shell. */
	public static void open(Shell parent) {
		new AboutDialog(parent).shell.open();
	}

	private AboutDialog(Shell parent) {
		Display display = parent.getDisplay();
		shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
		shell.setText("About Bio7");
		shell.setLayout(new FillLayout());
		image = HiDpiSplashHandler.createSplashImage(display);
		background = new Color(247, 249, 246);
		dark = new Color(31, 45, 37);
		gray = new Color(106, 118, 110);
		green = new Color(84, 150, 40);
		line = new Color(221, 228, 219);
		FontData base = display.getSystemFont().getFontData()[0];
		title = font(display, base, 14, SWT.BOLD);
		normal = font(display, base, 12, SWT.NORMAL);
		small = font(display, base, 10, SWT.NORMAL);
		button = font(display, base, 12, SWT.BOLD);
		shell.addDisposeListener(e -> {
			if (image != null) {
				image.dispose();
			}
			title.dispose();
			normal.dispose();
			small.dispose();
			button.dispose();
		});

		canvas = new Canvas(shell, SWT.DOUBLE_BUFFERED | SWT.NO_BACKGROUND);
		canvas.addListener(SWT.Paint, e -> paint(e.gc));
		canvas.addListener(SWT.MouseMove, e -> setHover(areaAt(e.x, e.y)));
		canvas.addListener(SWT.MouseExit, e -> setHover(null));
		canvas.addListener(SWT.MouseUp, e -> {
			Area a = areaAt(e.x, e.y);
			if (e.button == 1 && a != null) {
				a.action().run();
			}
		});
		/* Esc and Return close the dialog */
		shell.addListener(SWT.Traverse, e -> {
			if (e.detail == SWT.TRAVERSE_ESCAPE || e.detail == SWT.TRAVERSE_RETURN) {
				e.doit = false;
				shell.close();
			}
		});
		canvas.addListener(SWT.Traverse, e -> {
			if (e.detail == SWT.TRAVERSE_ESCAPE || e.detail == SWT.TRAVERSE_RETURN) {
				e.doit = false;
				shell.close();
			}
		});

		/* The size: the image and the text below (computed with a first layout of the text) */
		GC gc = new GC(canvas);
		int height = layout(gc);
		gc.dispose();
		Rectangle trim = shell.computeTrim(0, 0, WIDTH, height);
		shell.setSize(trim.width, trim.height);
		Rectangle p = parent.getBounds();
		shell.setLocation(p.x + (p.width - trim.width) / 2, p.y + Math.max(0, (p.height - trim.height) / 3));
		canvas.setFocus();
	}

	private static Font font(Display display, FontData base, int height, int style) {
		return new Font(display, new FontData(base.getName(), height, style));
	}

	/* ---------------- Content ---------------- */

	private static final String MANUAL = ApplicationActionBarAdvisor.BIO7_MANUAL;

	/* The version of Bio7, e.g., "4.0.0 (2026-11-24)" for 4.0.0.202611241605 */
	static String version() {
		Bundle bundle = Platform.getBundle("com.eco.bio7");
		if (bundle == null) {
			return "";
		}
		Version v = bundle.getVersion();
		String number = v.getMajor() + "." + v.getMinor() + "." + v.getMicro();
		Matcher m = Pattern.compile("(\\d{4})(\\d{2})(\\d{2})\\d*").matcher(v.getQualifier());
		return m.matches() ? number + " (" + m.group(1) + "-" + m.group(2) + "-" + m.group(3) + ")" : number;
	}

	/* Java, Eclipse and the operating system */
	static String system() {
		String java = "Java " + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")";
		Bundle platform = Platform.getBundle("org.eclipse.platform");
		if (platform == null) {
			platform = Platform.getBundle("org.eclipse.ui.workbench");
		}
		String eclipse = platform == null ? null
				: "Eclipse " + (platform.getSymbolicName().equals("org.eclipse.platform") ? platform.getVersion().getMajor() + "." + platform.getVersion().getMinor()
						: platform.getVersion().toString());
		String os = System.getProperty("os.name") + " " + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")";
		return java + "  ·  " + (eclipse != null ? eclipse + "  ·  " : "") + os;
	}

	/* The text of Copy Info (e.g., for a bug report) */
	private static String info() {
		return "Bio7 " + version() + "\n" + system().replace("  ·  ", "\n") + "\n";
	}

	/* ---------------- Layout and painting ---------------- */

	/* The positions of the links and buttons; returns the height of the dialog */
	private int layout(GC gc) {
		areas.clear();
		int y = IMAGE_HEIGHT + 14;
		/* Title, version line, then the links */
		y += height(gc, title) + 6;
		y += height(gc, normal) + 18;
		int x = LEFT;
		gc.setFont(normal);
		String[][] links = { { "bio7.org", "https://bio7.org" }, { "Manual", MANUAL }, { "Source Code", "https://github.com/Bio7/bio7" },
				{ "Releases", "https://github.com/Bio7/bio7/releases" } };
		for (String[] l : links) {
			Point size = gc.textExtent(l[0]);
			areas.add(new Area(new Rectangle(x, y, size.x, size.y), l[0], () -> openLink(l[1]), Kind.LINK));
			x += size.x + 28;
		}
		y += height(gc, normal) + 18;
		/* The line, the system and the license */
		y += 1 + 14;
		y += height(gc, small) + 4;
		y += height(gc, small) + 22;
		/* The buttons at the right: Copy Info, Installation Details (links) and Close */
		gc.setFont(button);
		Point close = gc.textExtent("Close");
		int bw = close.x + 44;
		int bh = close.y + 14;
		int right = WIDTH - LEFT;
		areas.add(new Area(new Rectangle(right - bw, y, bw, bh), "Close", shell::close, Kind.BUTTON));
		gc.setFont(small);
		int lx = LEFT;
		int ly = y + (bh - height(gc, small)) / 2;
		for (String[] l : new String[][] { { "Installation Details", "details" }, { "Copy Info", "copy" } }) {
			Point size = gc.textExtent(l[0]);
			Runnable action = l[1].equals("details") ? this::installationDetails : this::copyInfo;
			areas.add(new Area(new Rectangle(lx, ly, size.x, size.y), l[0], action, Kind.SMALL_LINK));
			lx += size.x + 24;
		}
		return y + bh + 26;
	}

	private static int height(GC gc, Font font) {
		gc.setFont(font);
		return gc.getFontMetrics().getHeight();
	}

	private void paint(GC gc) {
		Rectangle size = canvas.getClientArea();
		gc.setAdvanced(true);
		gc.setAntialias(SWT.ON);
		gc.setTextAntialias(SWT.ON);
		gc.setBackground(background);
		gc.fillRectangle(size);
		if (image != null) {
			gc.drawImage(image, 0, 0);
		}
		int y = IMAGE_HEIGHT + 14;
		text(gc, "An Integrated Development Environment for Models, Images and Data", title, dark, LEFT, y);
		y += height(gc, title) + 6;
		String version = version();
		text(gc, (version.isEmpty() ? "" : "Version " + version + "   ·   ") + "Developer: M. Austenfeld", normal, gray, LEFT, y);
		for (Area a : areas) {
			if (a.kind() == Kind.BUTTON) {
				paintButton(gc, a);
			} else {
				boolean link = a.kind() == Kind.LINK;
				boolean done = copied && a.text().equals("Copy Info");
				text(gc, done ? "Copied ✓" : a.text(), link ? normal : small, link || a == hover || done ? green : gray, a.bounds().x, a.bounds().y);
				if (a == hover) {
					gc.setForeground(green);
					int under = a.bounds().y + a.bounds().height - 1;
					gc.drawLine(a.bounds().x, under, a.bounds().x + a.bounds().width, under);
				}
			}
		}
		/* The line under the links, the system and the license */
		Area firstLink = areas.get(0);
		int ly = firstLink.bounds().y + firstLink.bounds().height + 18;
		gc.setForeground(line);
		gc.drawLine(LEFT, ly, WIDTH - LEFT, ly);
		ly += 14;
		text(gc, system(), small, gray, LEFT, ly);
		ly += height(gc, small) + 4;
		text(gc, "Eclipse Public License 2.0   ·   © 2007–2026 M. Austenfeld", small, gray, LEFT, ly);
	}

	private void paintButton(GC gc, Area a) {
		Rectangle r = a.bounds();
		gc.setBackground(a == hover ? dark : green);
		gc.fillRoundRectangle(r.x, r.y, r.width, r.height, r.height, r.height);
		gc.setFont(button);
		Point size = gc.textExtent(a.text());
		gc.setForeground(background);
		gc.drawText(a.text(), r.x + (r.width - size.x) / 2, r.y + (r.height - size.y) / 2, true);
	}

	private static void text(GC gc, String s, Font font, Color color, int x, int y) {
		gc.setFont(font);
		gc.setForeground(color);
		gc.drawText(s, x, y, true);
	}

	private Area areaAt(int x, int y) {
		for (Area a : areas) {
			Rectangle r = a.bounds();
			/* A few pixels around the text: easier to hit */
			if (x >= r.x - 3 && x <= r.x + r.width + 3 && y >= r.y - 3 && y <= r.y + r.height + 3) {
				return a;
			}
		}
		return null;
	}

	private void setHover(Area a) {
		if (a == hover) {
			return;
		}
		hover = a;
		canvas.setCursor(a != null ? canvas.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
		canvas.redraw();
	}

	/* ---------------- Actions ---------------- */

	/* A link in the Bio7 browser (the dialog is closed) */
	private void openLink(String url) {
		shell.close();
		BrowserUtil.setLocation(url);
	}

	private void copyInfo() {
		Clipboard clipboard = new Clipboard(shell.getDisplay());
		clipboard.setContents(new Object[] { info() }, new Transfer[] { TextTransfer.getInstance() });
		clipboard.dispose();
		copied = true;
		canvas.redraw();
		shell.getDisplay().timerExec(1500, () -> {
			if (!canvas.isDisposed()) {
				copied = false;
				canvas.redraw();
			}
		});
	}

	/* The installation details of Eclipse (plug-ins, configuration) */
	private void installationDetails() {
		shell.close();
		IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
		if (window == null) {
			return;
		}
		try {
			window.getService(IHandlerService.class).executeCommand("org.eclipse.ui.help.installationDialog", null);
		} catch (Exception e) {
			com.eco.bio7.Bio7Plugin.getDefault().getLog().error("Cannot open the installation details", e);
		}
	}
}
