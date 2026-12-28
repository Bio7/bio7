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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Chooses a lens of the Lensfun database for a photo (the camera of the EXIF;
 * the fixed lens of compact cameras and drones first) and converts its
 * distortion at the focal length of the photo. The database is read from an
 * installed Lensfun or a chosen folder.
 */
public class LensfunDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userNodeForPackage(LensfunDialog.class).node("lensfun");
	private static final Map<Path, Lensfun.Database> CACHE = new HashMap<>();

	private final Map<String, String> meta;
	private Text folder, filter, focal;
	private Label status;
	private org.eclipse.swt.widgets.List list;
	private Lensfun.Database db;
	private Lensfun.Camera camera;
	private List<Lensfun.Lens> shown = new ArrayList<>();
	private CameraModel.Lens result;
	private String resultName;

	/** @param meta the values of the photo (CameraModel.readMetadata) */
	public LensfunDialog(Shell shell, Map<String, String> meta) {
		super(shell);
		this.meta = meta;
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	/** The folder of the database: the chosen one or the first installed. */
	static Path folder() {
		String p = PREFS.get("folder", "");
		if (!p.isBlank() && Files.isDirectory(Path.of(p))) {
			return Path.of(p);
		}
		List<Path> c = Lensfun.candidates();
		return c.isEmpty() ? null : c.get(0);
	}

	/** The database of a folder (read once). */
	static synchronized Lensfun.Database database(Path folder) throws IOException {
		Lensfun.Database d = CACHE.get(folder);
		if (d == null) {
			d = Lensfun.read(folder);
			CACHE.put(folder, d);
		}
		return d;
	}

	/**
	 * The lens of a photo found automatically: the only fixed lens of the camera or
	 * the only lens matching the lens model of the EXIF (null if none or not
	 * unique).
	 *
	 * @return the lens and its name, or null
	 */
	static Object[] automatic(Map<String, String> meta) {
		Path f = folder();
		if (f == null || meta.get("make") == null) {
			return null;
		}
		try {
			Lensfun.Database d = database(f);
			Lensfun.Camera cam = d.camera(meta.get("make"), meta.get("cameraModel"));
			if (cam == null) {
				return null;
			}
			List<Lensfun.Lens> fixed = d.fixed(cam);
			List<Lensfun.Lens> found = new ArrayList<>(!fixed.isEmpty() ? fixed : meta.get("lens") != null ? d.lenses(cam, meta.get("lens")) : List.of());
			found.removeIf(l -> !"rectilinear".equals(l.type()));
			if (found.size() > 1 && meta.get("lens") != null) {
				/* The lens of the exact name (EXIF without the maker), the calibration of the next crop factor */
				String exif = Lensfun.compact(meta.get("lens"));
				List<Lensfun.Lens> exact = found.stream().filter(l -> l.models().stream().anyMatch(m -> Lensfun.compact(m).endsWith(exif))).toList();
				if (exact.stream().map(Lensfun.Lens::name).distinct().count() == 1) {
					Lensfun.Lens best = null;
					for (Lensfun.Lens l : exact) {
						if (best == null || Math.abs(Math.log(l.crop() / cam.crop())) < Math.abs(Math.log(best.crop() / cam.crop()))) {
							best = l;
						}
					}
					found = List.of(best);
				}
			}
			if (found.size() != 1) {
				return null;
			}
			Lensfun.Lens l = found.get(0);
			return new Object[] { toLens(l, cam, meta), cam.name() + ", " + l.name() };
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static CameraModel.Lens toLens(Lensfun.Lens l, Lensfun.Camera cam, Map<String, String> meta) {
		double f = meta.get("focalMm") != null ? Double.parseDouble(meta.get("focalMm")) : Double.NaN;
		return toLens(l, cam, meta, f);
	}

	private static CameraModel.Lens toLens(Lensfun.Lens l, Lensfun.Camera cam, Map<String, String> meta, double f) {
		return Lensfun.toLens(l, f, cam == null ? Double.NaN : cam.crop(), Integer.parseInt(meta.get("width")), Integer.parseInt(meta.get("height")));
	}

	/** The chosen lens (null if cancelled). */
	public CameraModel.Lens lens() {
		return result;
	}

	/** The camera and the lens of the result. */
	public String lensName() {
		return resultName;
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Lens from Lensfun");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		Label intro = new Label(c, SWT.WRAP);
		intro.setText("The distortion of the lens from the database of Lensfun (installed separately, e.g. with a package manager or darktable; "
				+ "the database is licensed under CC BY-SA 3.0). Update it with lensfun-update-data.");
		GridData id = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		id.widthHint = 520;
		intro.setLayoutData(id);
		new Label(c, SWT.NONE).setText("Database:");
		folder = new Text(c, SWT.BORDER);
		Path f = folder();
		folder.setText(f == null ? "" : f.toString());
		folder.setMessage("not found: choose the folder version_1 of Lensfun");
		folder.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button browse = new Button(c, SWT.PUSH);
		browse.setText("Browse...");
		browse.addListener(SWT.Selection, e -> {
			DirectoryDialog dd = new DirectoryDialog(getShell());
			String d = dd.open();
			if (d != null) {
				folder.setText(d);
				load();
			}
		});
		status = new Label(c, SWT.WRAP);
		GridData sd = new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1);
		sd.widthHint = 520;
		status.setLayoutData(sd);
		new Label(c, SWT.NONE).setText("Search:");
		filter = new Text(c, SWT.BORDER | SWT.SEARCH);
		filter.setMessage("maker or model of the lens");
		filter.setText(meta.getOrDefault("lens", ""));
		filter.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		filter.addListener(SWT.Modify, e -> fill());
		list = new org.eclipse.swt.widgets.List(c, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		GridData ld = new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1);
		ld.heightHint = 220;
		list.setLayoutData(ld);
		list.addListener(SWT.DefaultSelection, e -> okPressed());
		new Label(c, SWT.NONE).setText("Focal length (mm):");
		focal = new Text(c, SWT.BORDER);
		focal.setText(meta.getOrDefault("focalMm", ""));
		focal.setToolTipText("The focal length of the photo (EXIF); the calibration is interpolated between the calibrated focal lengths");
		focal.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		load();
		return c;
	}

	private void load() {
		db = null;
		camera = null;
		String f = folder.getText().trim();
		if (f.isEmpty() || !Files.isDirectory(Path.of(f))) {
			status.setText("No Lensfun database: install Lensfun (e.g., brew install lensfun, apt install liblensfun-data-v1) or choose its folder version_1.");
		} else {
			try {
				db = database(Path.of(f));
				camera = db.camera(meta.get("make"), meta.get("cameraModel"));
				status.setText(String.format(Locale.ROOT, "%d cameras, %d lenses. Camera of the photo: %s", db.cameras().size(), db.lenses().size(),
						camera != null ? camera.name() + " (crop factor " + camera.crop() + ")"
								: (meta.containsKey("model") ? meta.get("model") + " is not in the database" : "unknown") + ": search a lens by its maker or model (e.g., DJI)")
						.replace("&", "&&"));
				PREFS.put("folder", f);
			} catch (IOException e) {
				status.setText("The database could not be read: " + e.getMessage());
			}
		}
		status.getParent().layout(true);
		fill();
	}

	private void fill() {
		list.removeAll();
		shown = new ArrayList<>();
		if (db == null) {
			return;
		}
		shown = db.lenses(camera, filter.getText());
		if (shown.size() > 500) {
			shown = shown.subList(0, 500);
		}
		for (Lensfun.Lens l : shown) {
			double lo = l.minFocal(), hi = l.maxFocal();
			/* The mount of the camera if the lens is made for it, else the first mount */
			String mount = camera != null && l.mounts().contains(camera.mount()) ? camera.mount() : l.mounts().isEmpty() ? "-" : l.mounts().get(0);
			list.add(String.format(Locale.ROOT, "%s  (%s, %s mm, %s, crop %.2f)", l.name(), mount,
					lo == hi ? CameraModel.num(lo) : CameraModel.num(lo) + "-" + CameraModel.num(hi), l.distortions().get(0).model(), l.crop()));
		}
		if (!shown.isEmpty()) {
			list.select(0);
		}
		Button ok = getButton(IDialogConstants.OK_ID);
		if (ok != null) {
			ok.setEnabled(!shown.isEmpty());
		}
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		getButton(IDialogConstants.OK_ID).setText("Use");
		getButton(IDialogConstants.OK_ID).setEnabled(!shown.isEmpty());
	}

	@Override
	protected void okPressed() {
		int i = list.getSelectionIndex();
		if (i < 0 || i >= shown.size()) {
			return;
		}
		Lensfun.Lens l = shown.get(i);
		double f;
		try {
			f = focal.getText().isBlank() ? Double.NaN : Double.parseDouble(focal.getText().trim().replace(',', '.'));
		} catch (NumberFormatException e) {
			status.setText("Please enter a number as focal length (or nothing).");
			return;
		}
		if (!"rectilinear".equals(l.type())) {
			status.setText("The lens is a " + l.type() + " lens: only rectilinear lenses are supported.");
			return;
		}
		result = toLens(l, camera, meta, f);
		resultName = (camera != null ? camera.name() + ", " : "") + l.name();
		super.okPressed();
	}
}
