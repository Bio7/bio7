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

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;

import ij.ImagePlus;
import ij.gui.Roi;
import ij.io.Opener;
import ij.plugin.frame.RoiManager;

/**
 * Attachments of features: a field with the path of a file (e.g., a photo of a
 * field app like QField: DCIM/IMG_0423.jpg) or a web address. Images open in
 * ImageJ, other files with their program, web addresses in the browser. A
 * relative path is resolved against the folder of the file the layer was read
 * from (or saved to).
 */
final class GeoAttachments {

	/** The file a feature was read from (all formats; set on import). */
	static final String ORIGIN = "geo_origin";

	private static final String TITLE = "Show Attachment";
	private static final Set<String> IMAGES = Set.of("jpg", "jpeg", "png", "gif", "bmp", "tif", "tiff", "dcm", "pgm", "fits", "fit", "webp");

	private GeoAttachments() {
	}

	/* An attachment: the field and its value */
	record Attachment(String field, String value) {
	}

	/** The fields of a feature with a file path or a web address. */
	static List<Attachment> of(Roi r) {
		List<Attachment> out = new ArrayList<>();
		for (Map.Entry<String, String> e : GdalExport.attributes(r).entrySet()) {
			String v = e.getValue() == null ? "" : e.getValue().trim();
			if (isUrl(v) || v.matches("(?s)[^\\n]*[^\\s/\\\\]\\.[A-Za-z0-9]{2,5}") && !v.matches("[-+]?\\d*\\.?\\d+([eE][-+]?\\d+)?")) {
				out.add(new Attachment(e.getKey(), v));
			}
		}
		return out;
	}

	private static boolean isUrl(String v) {
		String l = v.toLowerCase(Locale.ROOT);
		return l.startsWith("http://") || l.startsWith("https://");
	}

	/**
	 * The file of a path: absolute, a file: URI, else relative to the folder of
	 * the layer file (null if unknown).
	 */
	static Path resolve(Roi r, String value) {
		try {
			Path p = value.toLowerCase(Locale.ROOT).startsWith("file:") ? Paths.get(java.net.URI.create(value)) : Paths.get(value.replace('\\', '/'));
			if (p.isAbsolute()) {
				return p;
			}
			for (String key : new String[] { ORIGIN, "geo_file" }) {
				String f = r.getProperty(key);
				if (f != null && !f.isBlank()) {
					Path parent = Paths.get(f).getParent();
					if (parent != null) {
						return parent.resolve(p).normalize();
					}
				}
			}
			return p.toAbsolutePath();
		} catch (IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
			return null;
		}
	}

	/*
	 * The selected feature: the selection on the image (a feature selected in the
	 * ROI Manager, the table or with a click), else the selected ROI of the ROI
	 * Manager
	 */
	static Roi selectedFeature(ImagePlus imp) {
		Roi r = imp == null ? null : imp.getRoi();
		if (r != null && !of(r).isEmpty()) {
			return r;
		}
		RoiManager rm = RoiManager.getInstance2();
		if (rm != null) {
			int i = rm.getSelectedIndex();
			if (i >= 0) {
				return rm.getRoi(i);
			}
		}
		return r;
	}

	/** Shows the attachment of the selected feature (a menu if it has more than one). */
	static void show(Shell shell, ImagePlus imp) {
		Roi f = selectedFeature(imp);
		if (f == null) {
			GeoAnalysis.info(shell, TITLE, "Select a feature: click it on the image, or select it in the table or in the ROI Manager.");
			return;
		}
		List<Attachment> list = of(f);
		if (list.isEmpty()) {
			GeoAnalysis.info(shell, TITLE, "The feature " + (f.getName() != null ? f.getName() + " " : "")
					+ "has no attachment: a field with the path of a file (e.g. photos/site_A.jpg, relative to the folder of the layer file) or a web address.");
			return;
		}
		if (list.size() == 1) {
			open(shell, f, list.get(0));
			return;
		}
		Menu menu = new Menu(shell, SWT.POP_UP);
		for (Attachment a : list) {
			MenuItem item = new MenuItem(menu, SWT.PUSH);
			item.setText(a.field() + ": " + a.value());
			item.addListener(SWT.Selection, e -> open(shell, f, a));
		}
		menu.setLocation(shell.getDisplay().getCursorLocation());
		menu.setVisible(true);
	}

	/** Opens an attachment: images in ImageJ, other files with their program, web addresses in the browser. */
	static void open(Shell shell, Roi feature, Attachment a) {
		if (isUrl(a.value())) {
			if (!Program.launch(a.value())) {
				MessageDialog.openError(shell, TITLE, "The web address could not be opened: " + a.value());
			}
			return;
		}
		Path p = resolve(feature, a.value());
		if (p == null || !Files.isRegularFile(p)) {
			MessageDialog.openError(shell, TITLE, "The file of the field " + a.field() + " was not found:\n" + (p != null ? p : a.value())
					+ (feature.getProperty(ORIGIN) == null && feature.getProperty("geo_file") == null ? "\n\nA relative path needs the layer file: open the layer from its file." : ""));
			return;
		}
		String name = p.getFileName().toString();
		String ext = name.lastIndexOf('.') >= 0 ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
		if (IMAGES.contains(ext)) {
			/* Not in the SWT thread (SWTImageJ opens the image with the SWT thread) */
			String path = p.toString();
			new Thread(() -> new Opener().open(path), "Open attachment").start();
		} else if (!Program.launch(p.toString())) {
			MessageDialog.openError(shell, TITLE, "No program found to open " + p);
		}
	}
}
