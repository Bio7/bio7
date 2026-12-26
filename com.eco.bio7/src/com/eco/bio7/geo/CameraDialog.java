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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.eco.bio7.gdal.CoordinateTransform;
import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalException;
import com.eco.bio7.gdal.SpatialReference;

import ij.ImagePlus;
import ij.WindowManager;
import ij.io.FileInfo;

/**
 * Lens correction and orthorectification of a camera photo (e.g., of a
 * quadcopter) with its camera model: the lens (focal length, principal point,
 * distortion), the position and the view direction (from the EXIF and XMP of
 * the photo or entered) and the ground (a plane below the camera or a terrain
 * model). A grid of pixels is projected to the ground (control points) and the
 * photo is warped with a thin plate spline (gdalwarp).
 */
public class CameraDialog extends Dialog {

	private static final Preferences PREFS = Preferences.userNodeForPackage(CameraDialog.class).node("camera");
	private static final String UTM = "UTM (automatic zone)";
	private static final String[] CRS = { UTM, "EPSG:25832", "EPSG:25833", "EPSG:3857" };
	private static final String[] MODES = { "Orthorectify (lens, position, view, ground)", "Lens correction only (an undistorted image)" };
	private static final String[] RESAMPLING = { "bilinear", "cubic", "lanczos", "near" };
	private static final int GRID = 21;

	private static final String[] MODELS = { "OpenCV (k1, k2, k3 radial, p1, p2 tangential)", "Lensfun poly3 (k1)", "Lensfun poly5 (k1, k2)", "Lensfun ptlens (a, b, c as k1, k2, k3)" };

	private Text unit, image, fx, fy, cx, cy, k1, k2, k3, p1, p2, lon, lat, height, altitude, yaw, pitch, roll, dem, pixelSize, output;
	private Combo mode, crs, resampling, model;
	private Label info;
	private Map<String, String> meta;

	public CameraDialog(Shell shell) {
		super(shell);
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell s) {
		super.configureShell(s);
		s.setText("Rectify Camera Photo (Lens, Position, View)");
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite c = (Composite) super.createDialogArea(parent);
		c.setLayout(new GridLayout(3, false));
		Label intro = new Label(c, SWT.WRAP);
		intro.setText("Corrects the lens distortion of a photo (e.g., of a quadcopter) and projects it to the ground with the position and view direction of the camera. "
				+ "The values are read from the EXIF and XMP of the photo (DJI with lens calibration, Parrot) and can be changed.");
		intro.setLayoutData(wide(3, 520));

		image = fileRow(c, "Photo:", "The photo (JPEG or TIFF with EXIF/XMP)", false);
		info = new Label(c, SWT.WRAP);
		info.setLayoutData(wide(3, 520));
		new Label(c, SWT.NONE).setText("Task:");
		mode = new Combo(c, SWT.READ_ONLY);
		mode.setItems(MODES);
		mode.select(PREFS.getInt("mode", 0));
		mode.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		mode.addListener(SWT.Selection, e -> update());

		Group lens = group(c, "Lens (pixels)");
		new Label(lens, SWT.NONE).setText("Distortion model:");
		model = new Combo(lens, SWT.READ_ONLY);
		model.setItems(MODELS);
		model.select(0);
		model.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		model.addListener(SWT.Selection, e -> update());
		Composite lensButtons = new Composite(lens, SWT.NONE);
		GridLayout bl = new GridLayout(3, false);
		bl.marginWidth = 0;
		bl.marginHeight = 0;
		lensButtons.setLayout(bl);
		lensButtons.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		Button lensfun = new Button(lensButtons, SWT.PUSH);
		lensfun.setText("Lensfun...");
		lensfun.setToolTipText("The distortion of the camera and lens from the Lensfun database (installed separately)");
		lensfun.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button calibration = new Button(lensButtons, SWT.PUSH);
		calibration.setText("Calibration...");
		calibration.setToolTipText("A camera calibration in the YAML format of OpenCV (e.g., from photos of a checkerboard with BoofCV)");
		calibration.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		calibration.addListener(SWT.Selection, e -> readCalibration());
		Button paste = new Button(lensButtons, SWT.PUSH);
		paste.setText("Paste");
		paste.setToolTipText("A camera calibration in the YAML format of OpenCV from the clipboard (e.g., copied by the BoofCV lens calibration)");
		paste.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		paste.addListener(SWT.Selection, e -> pasteCalibration());
		lensfun.addListener(SWT.Selection, e -> {
			if (meta == null) {
				info.setText("Please choose a photo first.");
				return;
			}
			LensfunDialog d = new LensfunDialog(getShell(), meta);
			if (d.open() == OK && d.lens() != null) {
				setLens(d.lens());
				/* The chosen lens replaces the lens found automatically */
				info.setText(withoutLens(info.getText()) + " Lens: " + d.lensName().replace("&", "&&") + " (Lensfun).");
				info.getParent().layout(true, true);
			}
		});
		fx = field(lens, "Focal length x:", "In pixels (from the DJI calibration or the 35 mm equivalent focal length)");
		fy = field(lens, "Focal length y:", "In pixels (usually the same as x)");
		cx = field(lens, "Principal point x:", "In pixels from the left edge (default: the center)");
		cy = field(lens, "Principal point y:", "In pixels from the upper edge (default: the center)");
		k1 = field(lens, "k1:", null);
		k2 = field(lens, "k2:", null);
		k3 = field(lens, "k3:", null);
		p1 = field(lens, "p1:", null);
		p2 = field(lens, "p2:", null);
		unit = field(lens, "Radius unit (px):", "Lensfun: the pixels of the radius 1 of the distortion model (the half of the shorter side of the calibration images)");

		Group pose = group(c, "Position and view of the camera");
		lon = field(pose, "Longitude:", "WGS 84, degrees");
		lat = field(pose, "Latitude:", "WGS 84, degrees");
		height = field(pose, "Height above ground:", "In m above a flat ground (without terrain model), e.g. the relative altitude above the takeoff point");
		altitude = field(pose, "Altitude (terrain model):", "In m in the vertical datum of the terrain model (with a terrain model; the absolute altitude of drones may be off by meters)");
		yaw = field(pose, "Yaw:", "Degrees clockwise from north (the direction of the upper image edge for nadir photos)");
		pitch = field(pose, "Pitch:", "Degrees from the horizon: -90 = nadir (straight down)");
		roll = field(pose, "Roll:", "Degrees about the view direction (usually 0 for a gimbal)");

		dem = fileRow(c, "Terrain model:", "Optional: a DEM (any coordinate system) instead of a flat ground", false);
		dem.setText(PREFS.get("dem", ""));
		dem.addListener(SWT.Modify, e -> update());
		new Label(c, SWT.NONE).setText("Coordinate system:");
		crs = new Combo(c, SWT.DROP_DOWN);
		crs.setItems(CRS);
		crs.setText(PREFS.get("crs", UTM));
		crs.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(c, SWT.NONE).setText("Pixel size:");
		pixelSize = new Text(c, SWT.BORDER);
		pixelSize.setMessage("automatic (the ground resolution at the image center)");
		pixelSize.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		new Label(c, SWT.NONE).setText("Resampling:");
		resampling = new Combo(c, SWT.READ_ONLY);
		resampling.setItems(RESAMPLING);
		resampling.select(0);
		resampling.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		output = fileRow(c, "Orthoimage:", "The GeoTIFF to write", true);

		image.addListener(SWT.Modify, e -> readPhoto());
		String current = currentFile();
		if (current != null) {
			image.setText(current);
		} else {
			readPhoto();
		}
		return c;
	}

	/* The file of the current image (if it is a photo) */
	private static String currentFile() {
		ImagePlus imp = WindowManager.getCurrentImage();
		FileInfo fi = imp == null ? null : imp.getOriginalFileInfo();
		if (fi == null || fi.directory == null || fi.fileName == null) {
			return null;
		}
		Path p = Path.of(fi.directory, fi.fileName);
		String n = p.toString().toLowerCase(Locale.ROOT);
		return Files.isRegularFile(p) && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".tif") || n.endsWith(".tiff") || n.endsWith(".dng")) ? p.toString() : null;
	}

	private void readPhoto() {
		meta = null;
		String f = image.getText().trim();
		if (f.isEmpty() || !Files.isRegularFile(Path.of(f))) {
			info.setText(f.isEmpty() ? "Please choose a photo." : "The photo does not exist.");
			update();
			return;
		}
		try {
			meta = CameraModel.readMetadata(Path.of(f));
		} catch (IOException | GdalException e) {
			info.setText("The photo could not be read: " + e.getMessage());
			update();
			return;
		}
		double w = Double.parseDouble(meta.get("width")), h = Double.parseDouble(meta.get("height"));
		StringBuilder s = new StringBuilder(meta.getOrDefault("model", "Camera") + ": " + meta.get("width") + " x " + meta.get("height") + " pixels");
		boolean dewarped = "1".equals(meta.get("dewarped"));
		if (meta.containsKey("fx") && !dewarped) {
			s.append(", lens calibration of the photo");
			model.select(0);
			set(unit, "");
			set(fx, meta.get("fx"));
			set(fy, meta.get("fy"));
			set(cx, meta.get("cx"));
			set(cy, meta.get("cy"));
			for (String k : new String[] { "k1", "k2", "k3", "p1", "p2" }) {
				set(text(k), meta.get(k));
			}
		} else if (!dewarped && LensfunDialog.automatic(meta) instanceof Object[] auto) {
			setLens((CameraModel.Lens) auto[0]);
			s.append(", lens from Lensfun: ").append(auto[1]);
		} else {
			model.select(0);
			set(unit, "");
			String focal = null;
			if (meta.containsKey("focal35")) {
				/* The 35 mm equivalent: the diagonal of 43.27 mm */
				focal = CameraModel.num(Math.round(Double.parseDouble(meta.get("focal35")) * Math.hypot(w, h) / 43.267 * 10) / 10.0);
				s.append(", focal length from the 35 mm equivalent (no distortion known: enter it if needed)");
			} else {
				s.append(", no focal length: please enter it");
			}
			if (dewarped) {
				s.append(" (the photo is already without distortion)");
			}
			set(fx, focal);
			set(fy, focal);
			set(cx, CameraModel.num(w / 2));
			set(cy, CameraModel.num(h / 2));
			for (String k : new String[] { "k1", "k2", "k3", "p1", "p2" }) {
				set(text(k), "0");
			}
		}
		set(lon, meta.get("lon"));
		set(lat, meta.get("lat"));
		set(height, meta.get("relativeAltitude"));
		set(altitude, meta.containsKey("absoluteAltitude") ? meta.get("absoluteAltitude") : meta.get("gpsAltitude"));
		set(yaw, meta.get("yaw"));
		set(pitch, meta.containsKey("pitch") ? meta.get("pitch") : "-90");
		set(roll, meta.containsKey("roll") ? meta.get("roll") : "0");
		if (!meta.containsKey("lat")) {
			s.append(". No GPS position: please enter it.");
		} else if (!meta.containsKey("yaw")) {
			s.append(". No view direction in the photo: please enter the yaw.");
		}
		/* "&" is a mnemonic of a label (e.g., "& compatibles" of Lensfun) */
		info.setText(s.toString().replace("&", "&&"));
		output.setText(f.replaceAll("\\.[A-Za-z0-9]+$", "") + "_ortho.tif");
		update();
	}

	/* A camera calibration of OpenCV (YAML text) from the clipboard for the lens */
	private void pasteCalibration() {
		if (meta == null) {
			info.setText("Please choose a photo first.");
			return;
		}
		Clipboard cb = new Clipboard(getShell().getDisplay());
		String text;
		try {
			text = (String) cb.getContents(TextTransfer.getInstance());
		} finally {
			cb.dispose();
		}
		if (text == null || !text.contains("camera_matrix")) {
			info.setText("The clipboard contains no camera calibration (the YAML of OpenCV with camera_matrix and distortion_coefficients).");
			info.getParent().layout(true, true);
			return;
		}
		try {
			applyCalibration(CameraModel.parseCalibration(text, Integer.parseInt(meta.get("width")), Integer.parseInt(meta.get("height"))), "from the clipboard");
		} catch (IOException | RuntimeException ex) {
			info.setText("The calibration could not be read: " + ex.getMessage());
			info.getParent().layout(true, true);
		}
	}

	private void applyCalibration(CameraModel.Calibration cal, String source) {
		setLens(cal.lens());
		/* The calibration replaces the lens found automatically or chosen before */
		String rms = Double.isNaN(cal.rms()) ? "" : String.format(Locale.ROOT, ", error %.2f px", cal.rms());
		info.setText(withoutLens(info.getText()) + " Lens: calibration " + source.replace("&", "&&") + " (" + cal.width() + " x " + cal.height() + rms + ").");
		info.getParent().layout(true, true);
	}

	/* A camera calibration of OpenCV (YAML) for the lens */
	private void readCalibration() {
		if (meta == null) {
			info.setText("Please choose a photo first.");
			return;
		}
		FileDialog fd = new FileDialog(getShell(), SWT.OPEN);
		fd.setText("Camera calibration (OpenCV YAML)");
		fd.setFilterExtensions(new String[] { "*.yaml;*.yml", "*.*" });
		String last = PREFS.get("calibration", "");
		if (!last.isEmpty()) {
			fd.setFilterPath(Path.of(last).getParent() == null ? null : Path.of(last).getParent().toString());
		}
		String f = fd.open();
		if (f == null) {
			return;
		}
		CameraModel.Calibration cal;
		try {
			cal = CameraModel.readCalibration(Path.of(f), Integer.parseInt(meta.get("width")), Integer.parseInt(meta.get("height")));
		} catch (IOException | RuntimeException ex) {
			info.setText("The calibration could not be read: " + ex.getMessage());
			info.getParent().layout(true, true);
			return;
		}
		PREFS.put("calibration", f);
		applyCalibration(cal, Path.of(f).getFileName().toString());
	}

	/* The information about the photo without the notes on its lens (replaced by a chosen lens) */
	private static String withoutLens(String text) {
		return text.replaceAll(" Lens: .*$", "").replaceAll(", lens from Lensfun: .*?(?=\\. |\\.$)", "").replace(", no focal length: please enter it", "")
				.replace(", focal length from the 35 mm equivalent (no distortion known: enter it if needed)", "");
	}

	private void setLens(CameraModel.Lens l) {
		set(fx, CameraModel.num(round(l.fx())));
		set(fy, CameraModel.num(round(l.fy())));
		set(cx, CameraModel.num(round(l.cx())));
		set(cy, CameraModel.num(round(l.cy())));
		set(k1, significant(l.k1()));
		set(k2, significant(l.k2()));
		set(k3, significant(l.k3()));
		set(p1, significant(l.p1()));
		set(p2, significant(l.p2()));
		model.select(l.model());
		set(unit, Double.isNaN(l.unit()) ? "" : CameraModel.num(round(l.unit())));
		update();
	}

	/* 9 significant digits (interpolated coefficients) */
	private static String significant(double v) {
		return v == 0 ? "0" : new java.math.BigDecimal(v).round(new java.math.MathContext(9)).stripTrailingZeros().toPlainString();
	}

	private static double round(double v) {
		return Math.round(v * 1000) / 1000.0;
	}

	private Text text(String key) {
		return switch (key) {
		case "k1" -> k1;
		case "k2" -> k2;
		case "k3" -> k3;
		case "p1" -> p1;
		default -> p2;
		};
	}

	private void update() {
		if (info.isDisposed()) {
			return;
		}
		boolean ortho = mode.getSelectionIndex() == 0, withDem = !dem.getText().isBlank();
		for (Control t : new Control[] { lon, lat, yaw, pitch, roll, dem, crs, pixelSize, resampling, output }) {
			t.setEnabled(ortho);
			if (t.getData("browse") instanceof Button b) {
				b.setEnabled(ortho);
			}
		}
		height.setEnabled(ortho && !withDem);
		int m = model.getSelectionIndex();
		p1.setEnabled(m == CameraModel.Lens.BROWN);
		p2.setEnabled(m == CameraModel.Lens.BROWN);
		k2.setEnabled(m != CameraModel.Lens.POLY3);
		k3.setEnabled(m == CameraModel.Lens.BROWN || m == CameraModel.Lens.PTLENS);
		unit.setEnabled(m != CameraModel.Lens.BROWN);
		altitude.setEnabled(ortho && withDem);
		info.getParent().layout(true, true);
		Button ok = getButton(IDialogConstants.OK_ID);
		if (ok != null) {
			ok.setEnabled(meta != null);
			ok.setText(ortho ? "Orthorectify" : "Correct");
		}
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		super.createButtonsForButtonBar(parent);
		update();
	}

	@Override
	protected void okPressed() {
		if (meta == null) {
			return;
		}
		CameraModel.Lens lens;
		try {
			double f1 = num(fx, "focal length x");
			int m = model.getSelectionIndex();
			boolean brown = m == CameraModel.Lens.BROWN;
			lens = new CameraModel.Lens(f1, fy.getText().isBlank() ? f1 : num(fy, "focal length y"), num(cx, "principal point x"), num(cy, "principal point y"), num(k1, "k1"),
					m == CameraModel.Lens.POLY3 ? 0 : num(k2, "k2"), brown || m == CameraModel.Lens.PTLENS ? num(k3, "k3") : 0, brown ? num(p1, "p1") : 0, brown ? num(p2, "p2") : 0, m,
					brown ? Double.NaN : num(unit, "radius unit"));
		} catch (IllegalArgumentException e) {
			info.setText(e.getMessage());
			return;
		}
		String src = image.getText().trim();
		PREFS.putInt("mode", mode.getSelectionIndex());
		Shell shell = getParentShell();
		if (mode.getSelectionIndex() == 1) {
			String summary = String.format(Locale.ROOT, "%s, f %.1f px, k1 %s, k2 %s, k3 %s, p1 %s, p2 %s", model.getText(), lens.fx(), CameraModel.num(lens.k1()),
					CameraModel.num(lens.k2()), CameraModel.num(lens.k3()), CameraModel.num(lens.p1()), CameraModel.num(lens.p2()));
			GdalHandler.run("Lens correction " + Path.of(src).getFileName(), shell, () -> {
				ImagePlus imp = CameraModel.undistort(GdalImageJ.open(Path.of(src)), lens);
				Display.getDefault().syncExec(imp::show);
				System.out.println("Lens correction of " + src + ": " + summary);
			});
			super.okPressed();
			return;
		}
		double lo, la, ya, pi, ro, z, px;
		String demFile = dem.getText().trim(), out = output.getText().trim();
		try {
			lo = num(lon, "longitude");
			la = num(lat, "latitude");
			ya = num(yaw, "yaw");
			pi = num(pitch, "pitch");
			ro = num(roll, "roll");
			z = demFile.isEmpty() ? num(height, "height above ground") : num(altitude, "altitude");
			px = pixelSize.getText().isBlank() ? Double.NaN : num(pixelSize, "pixel size");
		} catch (IllegalArgumentException e) {
			info.setText(e.getMessage());
			return;
		}
		if (!demFile.isEmpty() && !Files.isRegularFile(Path.of(demFile))) {
			info.setText("The terrain model does not exist.");
			return;
		}
		if (out.isEmpty()) {
			info.setText("Please choose the file of the orthoimage.");
			return;
		}
		if (pi > -15) {
			info.setText("The camera looks nearly horizontally (pitch " + pi + "°): please use a photo looking down (pitch below -15°).");
			return;
		}
		String srs = crs.getText().trim();
		if (UTM.equals(srs)) {
			srs = OrthoDialog.utm(lo, la);
		}
		PREFS.put("dem", demFile);
		PREFS.put("crs", crs.getText().trim());
		String target = srs, method = resampling.getText();
		int w = Integer.parseInt(meta.get("width")), h = Integer.parseInt(meta.get("height"));
		GdalHandler.run("Rectify " + Path.of(src).getFileName(), shell, () -> {
			Path dir = Files.createTempDirectory("camerarect");
			try {
				Result r = rectify(src, w, h, lens, lo, la, z, ya, pi, ro, demFile, target, px, method, Path.of(out), dir);
				ImagePlus imp = GdalImageJ.open(Path.of(out));
				Display.getDefault().syncExec(imp::show);
				GeoView.showFor(imp);
				System.out.println(String.format(Locale.ROOT, "Rectified %s: %s, %d control points, pixel size %.3g m%s%s", src, target, r.gcps(), r.pixelSize(),
						demFile.isEmpty() ? ", flat ground " + z + " m below the camera" : ", terrain model " + demFile, r.firstRow() > 0 ? ", rows above " + r.firstRow() + " left out (horizon)" : ""));
			} finally {
				try (var s = Files.list(dir)) {
					for (Path p : s.toList()) {
						Files.deleteIfExists(p);
					}
				}
				Files.deleteIfExists(dir);
			}
		});
		super.okPressed();
	}

	/** The result of a rectification: the control points, the pixel size and the first used row. */
	record Result(int gcps, double pixelSize, int firstRow) {
	}

	/**
	 * Projects a grid of pixels to the ground and warps the photo (thin plate
	 * spline through the control points).
	 *
	 * @param z the height above a flat ground (no DEM) or the altitude in the
	 *          datum of the DEM
	 */
	static Result rectify(String src, int w, int h, CameraModel.Lens lens, double lon, double lat, double z, double yaw, double pitch, double roll, String demFile, String srs,
			double pixelSize, String method, Path out, Path dir) throws IOException {
		double[] c, north;
		try (SpatialReference wgs = SpatialReference.fromEpsg(4326); SpatialReference t = SpatialReference.fromUserInput(srs); CoordinateTransform ct = wgs.transformTo(t)) {
			c = ct.transform(lon, lat);
			north = ct.transform(lon, lat + 0.001);
		}
		/* The grid north differs from the true north (meridian convergence) */
		double convergence = Math.toDegrees(Math.atan2(north[0] - c[0], north[1] - c[1]));
		CameraModel.Terrain terrain;
		double camZ, range;
		if (demFile.isEmpty()) {
			terrain = new CameraModel.Flat(0);
			camZ = z;
			range = 30 * z;
		} else {
			/* The ground below the camera (coarse), then the terrain model around the view at its resolution */
			Path coarse = dir.resolve("dem_coarse.tif"), d = dir.resolve("dem.tif");
			Gdal.warp(demFile, coarse.toString(), "-overwrite", "-t_srs", srs, "-r", "bilinear", "-te", Double.toString(c[0] - 100), Double.toString(c[1] - 100), Double.toString(c[0] + 100),
					Double.toString(c[1] + 100), "-tr", "10", "10", "-dstnodata", "nan", "-ot", "Float32");
			ImagePlus ci = GdalImageJ.open(coarse);
			double below = CameraModel.Grid.of(ci.getProcessor(), GdalExport.geoTransform(ci)).height(c[0], c[1]);
			if (Double.isNaN(below)) {
				throw new GdalException("The terrain model does not cover the position of the camera.");
			}
			if (z - below <= 0) {
				throw new GdalException(String.format(Locale.ROOT, "The camera altitude (%.1f m) is not above the terrain model (%.1f m): check the altitude and the vertical datum.", z, below));
			}
			double reach = 8 * (z - below) + 50;
			Gdal.warp(demFile, d.toString(), "-overwrite", "-t_srs", srs, "-r", "bilinear", "-te", Double.toString(c[0] - reach), Double.toString(c[1] - reach),
					Double.toString(c[0] + reach), Double.toString(c[1] + reach), "-dstnodata", "nan", "-ot", "Float32");
			ImagePlus di = GdalImageJ.open(d);
			CameraModel.Grid g = CameraModel.Grid.of(di.getProcessor(), GdalExport.geoTransform(di));
			terrain = g;
			camZ = z;
			range = 30 * (z - below);
		}
		CameraModel cam = new CameraModel(lens, c[0], c[1], camZ, yaw + convergence, pitch, roll);
		/* The first row of the grid with all points on the ground (below the horizon) */
		int firstRow = 0;
		for (int j = 0; j < GRID; j++) {
			double v = (double) h * j / (GRID - 1);
			boolean all = true;
			for (int i = 0; i < GRID && all; i++) {
				all = cam.ground((double) w * i / (GRID - 1), v, terrain, range) != null;
			}
			if (all) {
				firstRow = (int) Math.ceil(v);
				break;
			}
			if (j == GRID - 1) {
				throw new GdalException("The photo does not show the ground (check the pitch and the height).");
			}
		}
		List<String> t = new ArrayList<>(List.of("-of", "VRT", "-a_srs", srs));
		if (firstRow > 0) {
			t.addAll(List.of("-srcwin", "0", Integer.toString(firstRow), Integer.toString(w), Integer.toString(h - firstRow)));
		}
		int n = 0;
		for (int j = 0; j < GRID; j++) {
			double v = firstRow + (double) (h - firstRow) * j / (GRID - 1);
			for (int i = 0; i < GRID; i++) {
				double u = (double) w * i / (GRID - 1);
				double[] p = cam.ground(u, v, terrain, range);
				if (p != null) {
					t.addAll(List.of("-gcp", Double.toString(u), Double.toString(v - firstRow), Double.toString(p[0]), Double.toString(p[1]), Double.toString(p[2])));
					n++;
				}
			}
		}
		double size = pixelSize;
		if (Double.isNaN(size)) {
			double[] a = cam.ground(lens.cx(), Math.max(firstRow, lens.cy()), terrain, range), b = cam.ground(lens.cx() + 1, Math.max(firstRow, lens.cy()), terrain, range);
			size = a == null || b == null ? 1 : Math.hypot(b[0] - a[0], b[1] - a[1]);
			double e = Math.pow(10, Math.floor(Math.log10(size)) - 2);
			size = Math.round(size / e) * e;
		}
		Path vrt = dir.resolve("gcps.vrt");
		Gdal.translate(src, vrt.toString(), t.toArray(String[]::new));
		Files.deleteIfExists(out);
		Gdal.warp(vrt.toString(), out.toString(), "-overwrite", "-tps", "-r", method, "-tr", Double.toString(size), Double.toString(size), "-dstnodata", "0", "-co", "COMPRESS=DEFLATE",
				"-co", "BIGTIFF=IF_SAFER");
		return new Result(n, size, firstRow);
	}

	/* ---------------------------------------------------------------- widgets */

	private static double num(Text t, String name) {
		String s = t.getText().trim().replace(',', '.');
		if (s.isEmpty()) {
			throw new IllegalArgumentException("Please enter the " + name + ".");
		}
		try {
			return Double.parseDouble(s);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Please enter a number as " + name + ".");
		}
	}

	private static void set(Text t, String value) {
		t.setText(value == null ? "" : value);
	}

	private static GridData wide(int span, int width) {
		GridData d = new GridData(SWT.FILL, SWT.TOP, true, false, span, 1);
		d.widthHint = width;
		return d;
	}

	private static Group group(Composite c, String title) {
		Group g = new Group(c, SWT.NONE);
		g.setText(title);
		g.setLayout(new GridLayout(4, false));
		g.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
		return g;
	}

	private static Text field(Composite c, String label, String tip) {
		new Label(c, SWT.NONE).setText(label);
		Text t = new Text(c, SWT.BORDER);
		GridData d = new GridData(SWT.FILL, SWT.CENTER, true, false);
		d.widthHint = 110;
		t.setLayoutData(d);
		if (tip != null) {
			t.setToolTipText(tip);
		}
		return t;
	}

	private Text fileRow(Composite c, String label, String tip, boolean save) {
		new Label(c, SWT.NONE).setText(label);
		Text t = new Text(c, SWT.BORDER);
		t.setToolTipText(tip);
		GridData d = new GridData(SWT.FILL, SWT.CENTER, true, false);
		d.widthHint = 340;
		t.setLayoutData(d);
		Button b = new Button(c, SWT.PUSH);
		b.setText("Browse...");
		b.addListener(SWT.Selection, e -> {
			FileDialog fd = new FileDialog(getShell(), save ? SWT.SAVE : SWT.OPEN);
			if (save) {
				fd.setFilterExtensions(new String[] { "*.tif" });
				fd.setOverwrite(true);
			}
			String f = fd.open();
			if (f != null) {
				t.setText(f);
			}
		});
		t.setData("browse", b);
		return t;
	}
}
