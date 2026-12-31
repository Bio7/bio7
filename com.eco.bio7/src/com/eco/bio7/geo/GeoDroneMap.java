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
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;

import com.eco.bio7.gdal.Gdal;
import com.eco.bio7.gdal.GdalDataType;
import com.eco.bio7.gdal.GdalDataset;
import com.eco.bio7.gdal.ui.GdalActivation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ij.ImagePlus;

/**
 * Drone photos to an orthophoto, a surface model (DSM), a terrain model (DTM)
 * and the canopy height (DSM - DTM) with OpenDroneMap: the photos are sent to
 * a NodeODM server (the processing node of OpenDroneMap, e.g. started with
 * Docker on this computer: docker run -p 3000:3000 opendronemap/nodeodm), its
 * progress is shown in a job, the results are downloaded and opened.
 * OpenDroneMap does the photogrammetry (structure from motion, dense point
 * cloud, orthorectification with the surface model).
 */
final class GeoDroneMap {

	static final String TITLE = "Drone Orthomosaic (OpenDroneMap)";

	/** The default address of a NodeODM server on this computer. */
	static final String LOCAL = "http://localhost:3000";

	/** The Docker image of NodeODM. */
	static final String IMAGE = "opendronemap/nodeodm";

	static final String[] QUALITY = { "Fast (orthophoto only, no 3D surface)", "Standard (orthophoto, surface and terrain models)",
			"High (finer surface for plants, slower)" };
	static final int FAST = 0, STANDARD = 1, HIGH = 2;

	static final String PHOTOS = "*.jpg;*.jpeg;*.tif;*.tiff;*.dng";

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build();

	/** The options of a run. */
	static final class Options {
		String server = LOCAL, token = "", name = "";
		Path photos, gcp, output;
		boolean subfolders;
		int quality = STANDARD;
		/* cm per pixel of the orthophoto and the models (OpenDroneMap does not go below the pixel size of the photos) */
		double resolution = 1;
		boolean dtm = true, canopy = true, pointCloud, open = true;
		/* More options of OpenDroneMap: name=value separated by ; */
		String extra = "";
	}

	private GeoDroneMap() {
	}

	/* ---------------------------------------------------------------- dialog */

	static void open(Shell shell) {
		if (!GdalActivation.ensureLoaded(shell)) {
			return;
		}
		GeoOptionsDialog d = new GeoOptionsDialog(shell, TITLE,
				"Computes an orthophoto, a surface model and a terrain model from overlapping drone photos with OpenDroneMap (photogrammetry). "
						+ "The photos are sent to a NodeODM server, e.g. on this computer with Docker (Check... starts it). "
						+ "For centimetre positions use photos of an RTK drone or a file of ground control points. A job with progress and cancel.",
				"Start");
		int server = d.text("NodeODM server:", LOCAL, "The address of the NodeODM server (http://localhost:3000 for Docker on this computer)");
		d.button(server, "Check...", "Checks the server; on this computer it can be started with Docker", t -> {
			check(shell, t.strip());
			return null;
		});
		int token = d.text("Token (optional):", "", "Only for a server that asks for a token");
		int photos = d.text("Photo folder:", "", "The folder with the overlapping drone photos (JPEG or TIFF with their GPS positions)");
		d.button(photos, "Browse...", "Chooses the photo folder", t -> folder(shell, t, "Photo folder"));
		int sub = d.check("Include subfolders", false, null);
		int gcp = d.text("Ground control points (optional):", "",
				"A file gcp_list.txt of OpenDroneMap: the coordinate system in the first line, then: X Y Z pixel-x pixel-y photo-name per point. "
						+ "Not needed for photos of an RTK drone");
		d.button(gcp, "Browse...", "Chooses the file of ground control points", t -> file(shell, t));
		int output = d.text("Output folder:", "", "The results are written here; empty: the folder odm_results in the photo folder");
		d.button(output, "Browse...", "Chooses the output folder", t -> folder(shell, t, "Output folder"));
		int quality = d.choice("Quality:", QUALITY, STANDARD,
				"Fast: only an orthophoto (fast-orthophoto), good for flat ground. Standard: also a surface model (DSM) for the orthorectification. "
						+ "High: features and point cloud in high quality, better for plants and tall vegetation");
		int res = d.text("Resolution (cm per pixel):", "1",
				"Of the orthophoto and the models; OpenDroneMap does not go below the pixel size of the photos (about flight height / 37 cm)");
		int dtm = d.check("Terrain model (DTM)", true, "The ground below the vegetation (from the lowest points)");
		int chm = d.check("Canopy height (DSM - DTM)", true, "The height of the plants above the ground as a raster in metres");
		int cloud = d.check("Download the point cloud (LAZ)", false, "The dense point cloud (open it with Open Point Cloud as Raster)");
		int extra = d.text("More options:", "",
				"Options of OpenDroneMap as name=value separated by ; (e.g. pc-quality=ultra; min-num-features=15000; use-3dmesh=true)");
		int open = d.check("Open the results in ImageJ", true, "Large results are opened as a level in memory with the pyramid view (the full resolution when zoomed in)");
		d.onChange(x -> {
			boolean fast = x.live(quality).equals(QUALITY[FAST]);
			x.enable(dtm, !fast);
			x.enable(chm, !fast && Boolean.parseBoolean(x.live(dtm)));
			x.enable(cloud, !fast);
			String in = x.live(photos).strip();
			if (in.isEmpty()) {
				x.setStatus("Please choose the photo folder.");
			} else if (!Files.isDirectory(Path.of(in))) {
				x.setStatus("The photo folder does not exist.");
			} else {
				int n = GeoBatch.list(Path.of(in), Boolean.parseBoolean(x.live(sub)), PHOTOS, null, "").size();
				x.setStatus(n + " photo(s) found" + (n < 5 ? " (OpenDroneMap needs at least 5 overlapping photos)" : "") + ".");
			}
		});
		if (d.open() != org.eclipse.jface.window.Window.OK) {
			return;
		}
		Options o = new Options();
		o.server = d.get(server).strip().replaceAll("/+$", "");
		o.token = d.get(token).strip();
		String in = d.get(photos).strip();
		if (in.isEmpty() || !Files.isDirectory(Path.of(in))) {
			GeoAnalysis.info(shell, TITLE, "Please choose an existing photo folder.");
			return;
		}
		o.photos = Path.of(in);
		o.subfolders = Boolean.parseBoolean(d.get(sub));
		String g = d.get(gcp).strip();
		if (!g.isEmpty()) {
			if (!Files.isRegularFile(Path.of(g))) {
				GeoAnalysis.info(shell, TITLE, "The file of ground control points does not exist: " + g);
				return;
			}
			o.gcp = Path.of(g);
		}
		String out = d.get(output).strip();
		o.output = out.isEmpty() ? o.photos.resolve("odm_results") : Path.of(out);
		o.quality = Math.max(0, List.of(QUALITY).indexOf(d.get(quality)));
		try {
			o.resolution = Double.parseDouble(d.get(res).strip().replace(',', '.'));
		} catch (NumberFormatException e) {
			GeoAnalysis.info(shell, TITLE, "The resolution must be a number (cm per pixel).");
			return;
		}
		o.dtm = o.quality != FAST && Boolean.parseBoolean(d.get(dtm));
		o.canopy = o.dtm && Boolean.parseBoolean(d.get(chm));
		o.pointCloud = o.quality != FAST && Boolean.parseBoolean(d.get(cloud));
		o.extra = d.get(extra).strip();
		o.open = Boolean.parseBoolean(d.get(open));
		o.name = o.photos.getFileName() == null ? "Bio7" : o.photos.getFileName().toString();
		try {
			options(o);
		} catch (IllegalArgumentException e) {
			GeoAnalysis.info(shell, TITLE, e.getMessage());
			return;
		}
		start(o);
	}

	private static String folder(Shell shell, String current, String title) {
		DirectoryDialog dd = new DirectoryDialog(shell, SWT.OPEN);
		dd.setText(title);
		if (!current.isBlank() && Files.isDirectory(Path.of(current.strip()))) {
			dd.setFilterPath(current.strip());
		}
		return dd.open();
	}

	private static String file(Shell shell, String current) {
		FileDialog fd = new FileDialog(shell, SWT.OPEN);
		fd.setText("Ground control points");
		fd.setFilterExtensions(new String[] { "*.txt", "*.*" });
		if (!current.isBlank() && Files.isRegularFile(Path.of(current.strip()))) {
			fd.setFilterPath(Path.of(current.strip()).getParent().toString());
		}
		return fd.open();
	}

	/* ---------------------------------------------------------------- server */

	/** The version of NodeODM at the address (null: not reachable). */
	static String version(String server, String token) {
		try {
			HttpResponse<String> r = CLIENT.send(get(server, "/info", token, 10).build(), HttpResponse.BodyHandlers.ofString());
			if (r.statusCode() != 200) {
				return null;
			}
			JsonNode n = JSON.readTree(r.body());
			String v = n.path("version").asText("");
			String engine = n.path("engine").asText("") + " " + n.path("engineVersion").asText("");
			return v.isEmpty() ? null : "NodeODM " + v + (engine.isBlank() ? "" : " (" + engine.strip() + ")") + ", " + n.path("taskQueueCount").asInt(0) + " task(s) in the queue";
		} catch (IOException | InterruptedException | RuntimeException e) {
			return null;
		}
	}

	/* Checks the server; on this computer offers to start NodeODM with Docker */
	private static void check(Shell shell, String server) {
		String s = server.isEmpty() ? LOCAL : server.replaceAll("/+$", "");
		String[] found = new String[1];
		org.eclipse.swt.custom.BusyIndicator.showWhile(shell.getDisplay(), () -> found[0] = version(s, ""));
		String v = found[0];
		if (v != null) {
			MessageDialog.openInformation(shell, TITLE, "The server " + s + " is running: " + v + ".");
			return;
		}
		boolean local = s.matches("(?i)https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?");
		String docker = docker();
		if (!local) {
			MessageDialog.openInformation(shell, TITLE, "The server " + s + " can't be reached. Check the address and the network.");
			return;
		}
		if (docker == null) {
			MessageDialog.openInformation(shell, TITLE,
					"No NodeODM server is running on this computer and Docker was not found.\n\n"
							+ "Install Docker (Docker Desktop, OrbStack or Colima on macOS; Docker Engine on Linux), give it at least 8 GB of memory, then press Check... again. "
							+ "Or run NodeODM on another computer and enter its address.\n\nThe command: docker run -d -p 3000:3000 " + IMAGE);
			return;
		}
		int port = 3000;
		java.util.regex.Matcher m = java.util.regex.Pattern.compile(":(\\d+)$").matcher(s);
		if (m.find()) {
			port = Integer.parseInt(m.group(1));
		}
		if (!MessageDialog.openQuestion(shell, TITLE, "No NodeODM server is running on " + s + ".\n\nStart it with Docker now?\n\n" + docker + " run -d --rm -p " + port + ":3000 "
				+ IMAGE + "\n\nThe first start downloads the image of OpenDroneMap (several GB). Give Docker at least 8 GB of memory (16 GB or more for many photos).")) {
			return;
		}
		int p = port;
		Job job = new Job(TITLE + ": starting NodeODM") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				monitor.beginTask("Starting NodeODM with Docker (the first start downloads the image)", IProgressMonitor.UNKNOWN);
				try {
					Process proc = new ProcessBuilder(docker, "run", "-d", "--rm", "-p", p + ":3000", IMAGE).redirectErrorStream(true).start();
					String outText;
					try (InputStream is = proc.getInputStream()) {
						outText = new String(is.readAllBytes(), StandardCharsets.UTF_8).strip();
					}
					if (proc.waitFor() != 0) {
						String t = outText;
						Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "Docker could not start NodeODM:\n\n" + last(t, 1500)));
						return Status.OK_STATUS;
					}
					/* Waits until the server answers (at most 3 minutes) */
					for (int i = 0; i < 90 && !monitor.isCanceled(); i++) {
						String v2 = version(s, "");
						if (v2 != null) {
							Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE,
									"NodeODM is running on " + s + ": " + v2 + ".\n\nIt keeps running until Docker is stopped (docker stop <container>)."));
							return Status.OK_STATUS;
						}
						Thread.sleep(2000);
					}
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE,
							"NodeODM was started but does not answer yet on " + s + ". Check it in Docker and press Check... again."));
				} catch (IOException e) {
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "Docker could not be run: " + e.getMessage()));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					monitor.done();
				}
				return Status.OK_STATUS;
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/** The docker command (null: not found). */
	static String docker() {
		List<String> dirs = new ArrayList<>();
		String path = System.getenv("PATH");
		if (path != null) {
			dirs.addAll(List.of(path.split(java.io.File.pathSeparator)));
		}
		/* Not in the PATH of an application started from the Dock or the Finder */
		dirs.addAll(List.of("/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/Applications/Docker.app/Contents/Resources/bin", System.getProperty("user.home") + "/.orbstack/bin",
				"C:\\Program Files\\Docker\\Docker\\resources\\bin"));
		boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
		for (String d : dirs) {
			if (d.isBlank()) {
				continue;
			}
			Path p = Path.of(d, win ? "docker.exe" : "docker");
			if (Files.isExecutable(p)) {
				return p.toString();
			}
		}
		return null;
	}

	/* ---------------------------------------------------------------- options of OpenDroneMap */

	/** The options of OpenDroneMap as JSON ([{"name":..., "value":...}, ...]). */
	static String options(Options o) {
		java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
		double r = Math.max(0.1, o.resolution);
		m.put("orthophoto-resolution", r);
		if (o.quality == FAST) {
			m.put("fast-orthophoto", true);
		} else {
			m.put("dsm", true);
			m.put("dem-resolution", r);
			if (o.dtm) {
				m.put("dtm", true);
			}
			if (o.quality == HIGH) {
				m.put("feature-quality", "high");
				m.put("pc-quality", "high");
			}
		}
		for (String part : o.extra.split(";")) {
			String p = part.strip();
			if (p.isEmpty()) {
				continue;
			}
			int eq = p.indexOf('=');
			String name = (eq < 0 ? p : p.substring(0, eq)).strip().replaceFirst("^--", "");
			if (!name.matches("[a-z0-9][a-z0-9-]*")) {
				throw new IllegalArgumentException("Not an option of OpenDroneMap: \"" + p + "\" (name=value, separated by ;)");
			}
			String v = eq < 0 ? "true" : p.substring(eq + 1).strip();
			Object value = v;
			if (v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false")) {
				value = Boolean.parseBoolean(v);
			} else if (v.matches("-?\\d+")) {
				value = Long.parseLong(v);
			} else if (v.matches("-?\\d*\\.\\d+")) {
				value = Double.parseDouble(v);
			}
			m.put(name, value);
		}
		var arr = JSON.createArrayNode();
		m.forEach((k, v) -> {
			var n = arr.addObject().put("name", k);
			if (v instanceof Boolean b) {
				n.put("value", b);
			} else if (v instanceof Long l) {
				n.put("value", l);
			} else if (v instanceof Double dd) {
				n.put("value", dd);
			} else {
				n.put("value", v.toString());
			}
		});
		return arr.toString();
	}

	/* ---------------------------------------------------------------- the job */

	static final class CancelledException extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	/** The result of a run. */
	record Result(String uuid, List<Path> files, String log, double seconds) {
	}

	private static void start(Options o) {
		List<Path> photos = GeoBatch.list(o.photos, o.subfolders, PHOTOS, o.output, "");
		if (photos.size() < 2) {
			GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, "Only " + photos.size() + " photo(s) in " + o.photos + ": OpenDroneMap needs overlapping photos.");
			return;
		}
		Job job = new Job(TITLE + " (" + photos.size() + " photos)") {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				SubMonitor sm = SubMonitor.convert(monitor, TITLE, 1000);
				try {
					Result r = process(o, photos, new Progress() {
						SubMonitor phase;

						@Override
						public void phase(String name, int work, int steps) {
							phase = sm.split(work).setWorkRemaining(Math.max(1, steps));
							sm.setTaskName(TITLE + ": " + name);
						}

						@Override
						public void worked(int steps, String detail) {
							if (phase != null) {
								phase.worked(steps);
							}
							if (detail != null) {
								sm.subTask(detail);
							}
						}

						@Override
						public boolean cancelled() {
							return monitor.isCanceled();
						}
					});
					Display.getDefault().asyncExec(() -> report(o, r));
					if (o.open) {
						for (Path f : r.files()) {
							String n = f.getFileName().toString();
							if (!n.endsWith(".tif")) {
								continue;
							}
							if (GeoLargeRaster.isLarge(f)) {
								/* A level in memory, the full resolution in the pyramid view when zoomed in */
								GeoLargeRaster.openWithPyramid(f, n);
							} else {
								ImagePlus imp = GdalImageJ.open(f);
								imp.setTitle(n);
								GeoAnalysis.show(imp);
							}
						}
					}
					return Status.OK_STATUS;
				} catch (CancelledException e) {
					return Status.CANCEL_STATUS;
				} catch (Exception | LinkageError e) {
					String m = e.getMessage() == null ? e.toString() : e.getMessage();
					Display.getDefault().asyncExec(() -> GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, m));
					return Status.OK_STATUS;
				} finally {
					monitor.done();
				}
			}
		};
		job.setUser(true);
		job.schedule();
	}

	/** The progress of a run (from the job, or a test). */
	interface Progress {
		void phase(String name, int work, int steps);

		void worked(int steps, String detail);

		boolean cancelled();
	}

	/**
	 * Sends the photos to the server, follows the processing and downloads the
	 * results to the output folder (not in the UI thread).
	 */
	static Result process(Options o, List<Path> photos, Progress p) throws IOException, InterruptedException {
		long t0 = System.nanoTime();
		String v = version(o.server, o.token);
		if (v == null) {
			throw new IOException("The NodeODM server " + o.server + " can't be reached. Start it (Check... in the dialog) or enter the right address.");
		}
		Files.createDirectories(o.output);
		/* A new task, the photos one by one, then the start */
		p.phase("Sending the photos", 250, photos.size() + 2);
		String init = form(o.server, "/task/new/init", o.token, "name", o.name + " (Bio7)", "options", options(o));
		String uuid = JSON.readTree(init).path("uuid").asText("");
		if (uuid.isEmpty()) {
			throw new IOException("NodeODM did not create the task: " + error(init));
		}
		try {
			List<Path> upload = new ArrayList<>(photos);
			if (o.gcp != null) {
				/* NodeODM takes a .txt file among the images as the ground control points */
				Path g = Files.createTempDirectory("bio7odm").resolve("gcp_list.txt");
				Files.copy(o.gcp, g, StandardCopyOption.REPLACE_EXISTING);
				upload.add(g);
			}
			for (int i = 0; i < upload.size(); i++) {
				if (p.cancelled()) {
					throw new CancelledException();
				}
				Path f = upload.get(i);
				String answer = upload(o.server, "/task/new/upload/" + uuid, o.token, f);
				if (!JSON.readTree(answer).path("success").asBoolean(false)) {
					throw new IOException("The upload of " + f.getFileName() + " failed: " + error(answer));
				}
				p.worked(1, (i + 1) + " of " + upload.size() + ": " + f.getFileName());
			}
			String commit = form(o.server, "/task/new/commit/" + uuid, o.token);
			if (JSON.readTree(commit).path("uuid").asText("").isEmpty()) {
				throw new IOException("NodeODM did not start the task: " + error(commit));
			}
			p.worked(1, "Processing started");

			/* Follows the processing (status 10 queued, 20 running, 30 failed, 40 completed, 50 canceled) */
			p.phase("Processing in OpenDroneMap", 600, 100);
			StringBuilder log = new StringBuilder();
			int line = 0, done = 0;
			while (true) {
				if (p.cancelled()) {
					form(o.server, "/task/cancel", o.token, "uuid", uuid);
					throw new CancelledException();
				}
				JsonNode info = JSON.readTree(text(get(o.server, "/task/" + uuid + "/info", o.token, 60).build()));
				int code = info.path("status").path("code").asInt(0);
				JsonNode out = JSON.readTree(text(get(o.server, "/task/" + uuid + "/output?line=" + line, o.token, 60).build()));
				String lastLine = null;
				for (JsonNode l : out) {
					log.append(l.asText()).append('\n');
					if (!l.asText().isBlank()) {
						lastLine = l.asText().strip();
					}
					line++;
				}
				int progress = (int) Math.round(info.path("progress").asDouble(0));
				if (progress > done) {
					p.worked(progress - done, null);
					done = progress;
				}
				if (lastLine != null) {
					p.worked(0, (code == 10 ? "In the queue: " : progress + " %: ") + shorten(lastLine, 120));
				}
				if (code == 40) {
					break;
				}
				if (code == 30 || code == 50) {
					Files.writeString(o.output.resolve("odm_log.txt"), log);
					String err = info.path("status").path("errorMessage").asText("");
					throw new IOException("OpenDroneMap " + (code == 30 ? "failed" : "was canceled") + (err.isEmpty() ? "" : ": " + err) + "\n\nThe last lines of the log ("
							+ o.output.resolve("odm_log.txt") + "):\n\n" + last(log.toString(), 1800));
				}
				Thread.sleep(3000);
			}
			Files.writeString(o.output.resolve("odm_log.txt"), log);

			/* The results */
			List<String> assets = new ArrayList<>(List.of("orthophoto.tif"));
			if (o.quality != FAST) {
				assets.add("dsm.tif");
				if (o.dtm) {
					assets.add("dtm.tif");
				}
				if (o.pointCloud) {
					assets.add("georeferenced_model.laz");
				}
			}
			p.phase("Downloading the results", 100, assets.size());
			List<Path> files = new ArrayList<>();
			for (String a : assets) {
				if (p.cancelled()) {
					throw new CancelledException();
				}
				Path target = o.output.resolve(a);
				HttpResponse<Path> r = CLIENT.send(get(o.server, "/task/" + uuid + "/download/" + a, o.token, 3600).build(),
						HttpResponse.BodyHandlers.ofFile(target));
				if (r.statusCode() == 200 && Files.size(target) > 0 && !looksLikeJson(target)) {
					files.add(target);
				} else {
					Files.deleteIfExists(target);
				}
				p.worked(1, a);
			}
			if (files.stream().noneMatch(f -> f.getFileName().toString().equals("orthophoto.tif"))) {
				throw new IOException("OpenDroneMap finished but delivered no orthophoto. The log: " + o.output.resolve("odm_log.txt"));
			}

			/* The canopy height: the surface model minus the terrain model on its grid */
			p.phase("Canopy height", 30, 1);
			Path dsm = o.output.resolve("dsm.tif"), dtm = o.output.resolve("dtm.tif");
			if (o.canopy && files.contains(dsm) && files.contains(dtm)) {
				Path chm = o.output.resolve("canopy_height.tif");
				canopyHeight(dsm, dtm, chm);
				files.add(chm);
			}
			p.worked(1, null);

			/* Overviews for large rasters without them: fast zooming out in the pyramid view */
			p.phase("Overviews", 20, files.size());
			for (Path f : files) {
				if (p.cancelled()) {
					throw new CancelledException();
				}
				if (f.getFileName().toString().endsWith(".tif") && overviews(f)) {
					p.worked(1, "Overviews of " + f.getFileName());
				} else {
					p.worked(1, null);
				}
			}
			return new Result(uuid, files, log.toString(), (System.nanoTime() - t0) / 1e9);
		} finally {
			/* The task is removed from the server (its files are in the output folder) */
			try {
				form(o.server, "/task/remove", o.token, "uuid", uuid);
			} catch (IOException | RuntimeException e) {
				/* The server keeps it until it cleans up */
			}
		}
	}

	/**
	 * Builds the overviews of a raster larger than 4096 pixels on a side that has
	 * none (factors 2, 4, 8, ... down to about 512 pixels; average). An existing
	 * file gets them as .ovr next to it. True if they were built.
	 */
	static boolean overviews(Path file) {
		try (GdalDataset ds = Gdal.open(file)) {
			int size = Math.max(ds.width(), ds.height());
			if (size <= 4096 || ds.band(1).overviewCount() > 0) {
				return false;
			}
			List<Integer> f = new ArrayList<>();
			for (int k = 2; size / k >= 512; k *= 2) {
				f.add(k);
			}
			ds.buildOverviews("AVERAGE", f.stream().mapToInt(Integer::intValue).toArray(), null);
			return true;
		}
	}

	/**
	 * The canopy height in metres (surface model minus terrain model warped to the
	 * grid of the surface model; no data where one of them has none).
	 */
	static void canopyHeight(Path dsm, Path dtm, Path out) {
		try (GdalDataset s = Gdal.open(dsm); GdalDataset t = Gdal.open(dtm)) {
			int w = s.width(), h = s.height();
			double[] gt = s.geoTransform();
			double minX = gt[0], maxY = gt[3], maxX = gt[0] + w * gt[1], minY = gt[3] + h * gt[5];
			Double sNo = s.band(1).noData(), tNo = t.band(1).noData();
			try (GdalDataset tw = Gdal.warp(t, "", "-of", "MEM", "-t_srs", s.projection(), "-te", Double.toString(minX), Double.toString(minY), Double.toString(maxX),
					Double.toString(maxY), "-ts", Integer.toString(w), Integer.toString(h), "-r", "bilinear", "-dstnodata", "-9999");
					GdalDataset o = Gdal.create(out.toString(), "GTiff", w, h, 1, GdalDataType.FLOAT32, "COMPRESS=DEFLATE", "TILED=YES", "PREDICTOR=3")) {
				o.setGeoTransform(gt);
				o.setProjection(s.projection());
				o.band(1).setNoData(-9999);
				/* In strips (large models) */
				int rows = Math.max(1, (int) Math.min(h, 16_000_000L / Math.max(1, w)));
				for (int y = 0; y < h; y += rows) {
					int n = Math.min(rows, h - y);
					float[] a = s.band(1).readFloats(0, y, w, n), b = tw.band(1).readFloats(0, y, w, n);
					float[] c = new float[a.length];
					for (int i = 0; i < c.length; i++) {
						boolean none = Float.isNaN(a[i]) || Float.isNaN(b[i]) || b[i] == -9999f || (sNo != null && a[i] == sNo.floatValue())
								|| (tNo != null && b[i] == tNo.floatValue());
						c[i] = none ? -9999f : Math.max(0, a[i] - b[i]);
					}
					o.band(1).write(0, y, w, n, c);
				}
			}
		}
	}

	private static void report(Options o, Result r) {
		StringBuilder s = new StringBuilder("OpenDroneMap finished in ").append(String.format(Locale.ROOT, "%.0f", r.seconds() / 60)).append(" min. The results in ")
				.append(o.output).append(":\n");
		for (Path f : r.files()) {
			s.append("\n").append(f.getFileName());
			String n = f.getFileName().toString();
			if (n.endsWith(".tif")) {
				try (GdalDataset ds = Gdal.open(f)) {
					double px = Math.abs(ds.geoTransform()[1]) * 100;
					s.append(String.format(Locale.ROOT, ": %d x %d pixels, %.2f cm per pixel", ds.width(), ds.height(), px));
				} catch (RuntimeException e) {
					/* Only the name */
				}
			}
		}
		s.append("\n\nThe rasters are in UTM (metres), so lengths and areas can be measured directly. The log: odm_log.txt.");
		GeoAnalysis.info(Display.getDefault().getActiveShell(), TITLE, s.toString());
	}

	/* ---------------------------------------------------------------- HTTP */

	private static String url(String server, String path, String token) {
		String u = server + path;
		return token.isEmpty() ? u : u + (u.contains("?") ? "&" : "?") + "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
	}

	private static HttpRequest.Builder get(String server, String path, String token, int seconds) {
		return HttpRequest.newBuilder(URI.create(url(server, path, token))).timeout(Duration.ofSeconds(seconds)).GET();
	}

	private static String text(HttpRequest r) throws IOException, InterruptedException {
		HttpResponse<String> a = CLIENT.send(r, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (a.statusCode() / 100 != 2) {
			throw new IOException("HTTP " + a.statusCode() + " from " + r.uri().getPath() + ": " + error(a.body()));
		}
		return a.body();
	}

	/* A POST of form fields (name, value, name, value, ...) as multipart */
	private static String form(String server, String path, String token, String... fields) throws IOException, InterruptedException {
		String b = "----bio7" + UUID.randomUUID();
		List<HttpRequest.BodyPublisher> parts = new ArrayList<>();
		for (int i = 0; i + 1 < fields.length; i += 2) {
			parts.add(HttpRequest.BodyPublishers.ofString("--" + b + "\r\nContent-Disposition: form-data; name=\"" + fields[i] + "\"\r\n\r\n" + fields[i + 1] + "\r\n",
					StandardCharsets.UTF_8));
		}
		parts.add(HttpRequest.BodyPublishers.ofString("--" + b + "--\r\n"));
		return text(HttpRequest.newBuilder(URI.create(url(server, path, token))).timeout(Duration.ofSeconds(120)).header("Content-Type", "multipart/form-data; boundary=" + b)
				.POST(HttpRequest.BodyPublishers.concat(parts.toArray(HttpRequest.BodyPublisher[]::new))).build());
	}

	/* A POST of one file in the field "images" */
	private static String upload(String server, String path, String token, Path file) throws IOException, InterruptedException {
		String b = "----bio7" + UUID.randomUUID();
		String name = file.getFileName().toString().replace("\"", "");
		HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.concat(
				HttpRequest.BodyPublishers.ofString("--" + b + "\r\nContent-Disposition: form-data; name=\"images\"; filename=\"" + name
						+ "\"\r\nContent-Type: application/octet-stream\r\n\r\n", StandardCharsets.UTF_8),
				HttpRequest.BodyPublishers.ofFile(file), HttpRequest.BodyPublishers.ofString("\r\n--" + b + "--\r\n"));
		return text(HttpRequest.newBuilder(URI.create(url(server, path, token))).timeout(Duration.ofSeconds(600)).header("Content-Type", "multipart/form-data; boundary=" + b)
				.POST(body).build());
	}

	private static String error(String json) {
		try {
			String e = JSON.readTree(json).path("error").asText("");
			return e.isEmpty() ? shorten(json, 300) : e;
		} catch (IOException e) {
			return shorten(json, 300);
		}
	}

	private static boolean looksLikeJson(Path f) throws IOException {
		if (Files.size(f) > 4096) {
			return false;
		}
		String s = Files.readString(f, StandardCharsets.ISO_8859_1).strip();
		return s.startsWith("{") && s.contains("\"error\"");
	}

	private static String shorten(String s, int n) {
		return s.length() <= n ? s : s.substring(0, n) + "...";
	}

	private static String last(String s, int n) {
		return s.length() <= n ? s : "..." + s.substring(s.length() - n);
	}
}
