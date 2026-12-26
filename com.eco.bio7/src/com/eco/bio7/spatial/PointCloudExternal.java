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
package com.eco.bio7.spatial;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.eclipse.core.runtime.IProgressMonitor;

import com.eco.bio7.Bio7Plugin;
import com.eco.bio7.loader3d.LasData;
import com.eco.bio7.loader3d.LasReader;
import com.eco.bio7.preferences.PreferenceConstants;
import com.eco.bio7.pybridge.PythonEnvironment;
import com.eco.bio7.rbridge.RLocator;

/**
 * Reads point clouds with R (the package rlas, also used by lidR) or Python
 * (laspy with the backend lazrs or laszip), e.g., compressed LAZ files: the
 * program converts the file (thinned to every n-th point) to a temporary LAS
 * file which is read by the LasReader. R and Python run as own processes (the
 * R of the preferences with the package location of Bio7, the Python of Bio7),
 * the consoles are not used.
 */
public final class PointCloudExternal {

	/** The result of a check of R or Python. */
	public record Availability(boolean available, String description) {
	}

	private static final String R_PROBE = "if (requireNamespace('rlas', quietly = TRUE)) cat('rlas', as.character(utils::packageVersion('rlas'))) else cat('none')";

	private static final String R_CONVERT = "a <- commandArgs(trailingOnly = TRUE); k <- as.integer(a[3]);"
			+ " flt <- if (k > 1) paste('-keep_every_nth', k) else '';"
			+ " h <- rlas::read.lasheader(a[1]); d <- rlas::read.las(a[1], filter = flt);"
			+ " rlas::write.las(a[2], h, d); cat('converted', nrow(d))";

	private static final String PY_PROBE = """
			import laspy
			print('laspy', laspy.__version__, ','.join(b.name for b in laspy.LazBackend.detect_available()))
			""";

	private static final String PY_CONVERT = """
			import sys, laspy, numpy as np
			src, dst, step = sys.argv[1], sys.argv[2], int(sys.argv[3])
			with laspy.open(src) as r:
			    total = r.header.point_count
			    with laspy.open(dst, mode='w', header=r.header, do_compress=False) as w:
			        done = 0
			        for pts in r.chunk_iterator(1000000):
			            n = len(pts)
			            if step > 1:
			                pts = pts[((np.arange(n) + done) % step) == 0]
			            if len(pts):
			                w.write_points(pts)
			            done += n
			            print('progress', done, total, flush=True)
			""";

	private static volatile Availability rCache, pythonCache;

	private PointCloudExternal() {
	}

	/** Checks if R with the package rlas is available (a positive result is kept). */
	public static Availability checkR() {
		Availability cached = rCache;
		if (cached != null && cached.available()) {
			return cached;
		}
		String rscript = rscript();
		Availability result;
		if (rscript == null) {
			result = new Availability(false, "R was not found (see the R preferences)");
		} else {
			Result r = run(List.of(rscript, "-e", libraryPaths() + R_PROBE), null, null);
			String out = r.output.trim();
			int i = out.lastIndexOf("rlas ");
			result = r.exit == 0 && i >= 0 ? new Availability(true, "R: " + out.substring(i))
					: new Availability(false, "R: the package rlas is not installed (install.packages(\"lidR\") or \"rlas\")");
		}
		rCache = result;
		return result;
	}

	/** The last result of checkR (null if not checked). */
	public static Availability checkRCached() {
		return rCache;
	}

	/** The last result of checkPython (null if not checked). */
	public static Availability checkPythonCached() {
		return pythonCache;
	}

	/** Checks if Python with laspy and a LAZ backend is available (a positive result is kept). */
	public static Availability checkPython() {
		Availability cached = pythonCache;
		if (cached != null && cached.available()) {
			return cached;
		}
		String python = PythonEnvironment.executable();
		Availability result;
		if (python == null) {
			result = new Availability(false, "Python was not found (see the Python preferences)");
		} else {
			Result r = run(List.of(python, "-c", PY_PROBE), null, null);
			String line = lastLine(r.output, "laspy ");
			if (r.exit != 0 || line == null) {
				result = new Availability(false, "Python: laspy is not installed (pip install \"laspy[lazrs]\")");
			} else {
				String[] parts = line.split(" ");
				boolean laz = parts.length > 2 && !parts[2].isBlank();
				result = new Availability(true, "Python: laspy " + parts[1]
						+ (laz ? " (LAZ: " + parts[2] + ")" : " (no LAZ backend: pip install lazrs)"));
			}
		}
		pythonCache = result;
		return result;
	}

	/**
	 * Reads a point cloud with R (rlas): the file is converted to a temporary LAS
	 * file (every n-th point if it has more points than the maximum).
	 *
	 * @return the points or null if canceled
	 */
	public static LasData readWithR(File file, long maxPoints, IProgressMonitor monitor) throws IOException {
		String rscript = rscript();
		if (rscript == null) {
			throw new IOException("R was not found (see the R preferences)");
		}
		return convertAndRead(file, maxPoints, monitor, "R (rlas)",
				(tmp, step) -> List.of(rscript, "-e", libraryPaths() + R_CONVERT, file.getAbsolutePath(),
						tmp.getAbsolutePath(), Long.toString(step)));
	}

	/**
	 * Reads a point cloud with Python (laspy): the file is converted to a
	 * temporary LAS file (every n-th point if it has more points than the
	 * maximum).
	 *
	 * @return the points or null if canceled
	 */
	public static LasData readWithPython(File file, long maxPoints, IProgressMonitor monitor) throws IOException {
		String python = PythonEnvironment.executable();
		if (python == null) {
			throw new IOException("Python was not found (see the Python preferences)");
		}
		return convertAndRead(file, maxPoints, monitor, "Python (laspy)", (tmp, step) -> List.of(python, "-c",
				PY_CONVERT, file.getAbsolutePath(), tmp.getAbsolutePath(), Long.toString(step)));
	}

	private interface Command {
		List<String> of(File tmp, long step);
	}

	/**
	 * Converts a file (e.g., LAZ) with R or Python to a temporary LAS file (every
	 * step-th point). The caller deletes the file.
	 *
	 * @param useR true for R (rlas), false for Python (laspy)
	 * @return the temporary LAS file or null if canceled
	 */
	public static File convert(File file, long step, boolean useR, IProgressMonitor monitor) throws IOException {
		Command command;
		String program;
		if (useR) {
			String rscript = rscript();
			if (rscript == null) {
				throw new IOException("R was not found (see the R preferences)");
			}
			program = "R (rlas)";
			command = (tmp, s) -> List.of(rscript, "-e", libraryPaths() + R_CONVERT, file.getAbsolutePath(),
					tmp.getAbsolutePath(), Long.toString(s));
		} else {
			String python = PythonEnvironment.executable();
			if (python == null) {
				throw new IOException("Python was not found (see the Python preferences)");
			}
			program = "Python (laspy)";
			command = (tmp, s) -> List.of(python, "-c", PY_CONVERT, file.getAbsolutePath(), tmp.getAbsolutePath(),
					Long.toString(s));
		}
		return convert(file, step, monitor, program, command, 1000);
	}

	/* The conversion to a temporary file with the progress (of Python) up to the given work */
	private static File convert(File file, long step, IProgressMonitor monitor, String program, Command command,
			int work) throws IOException {
		File tmp = File.createTempFile("bio7_pointcloud_", ".las");
		tmp.deleteOnExit();
		boolean ok = false;
		try {
			final int[] reported = { 0 };
			Result r = run(command.of(tmp, step), monitor, line -> {
				/* The progress of Python: "progress done total" */
				String[] p = line.trim().split(" ");
				if (p.length == 3 && p[0].equals("progress")) {
					try {
						int w = (int) (work * Long.parseLong(p[1]) / Math.max(1, Long.parseLong(p[2])));
						if (w > reported[0]) {
							monitor.worked(w - reported[0]);
							reported[0] = w;
						}
					} catch (NumberFormatException e) {
						// no progress
					}
				}
			});
			if (monitor.isCanceled()) {
				return null;
			}
			if (r.exit != 0 || tmp.length() == 0) {
				throw new IOException(program + " can't convert the file: " + tail(r.output));
			}
			if (reported[0] < work) {
				monitor.worked(work - reported[0]);
			}
			ok = true;
			return tmp;
		} finally {
			if (!ok) {
				tmp.delete();
			}
		}
	}

	private static LasData convertAndRead(File file, long maxPoints, IProgressMonitor monitor, String program,
			Command command) throws IOException {
		/* The header is not compressed (also in LAZ files): the number of points for the thinning */
		LasReader.Header header = LasReader.readHeader(file);
		long limit = maxPoints > 0 ? Math.min(maxPoints, Integer.MAX_VALUE / 3) : Integer.MAX_VALUE / 3;
		long step = Math.max(1, (header.pointCount + limit - 1) / limit);
		monitor.beginTask("Convert " + file.getName() + " with " + program, 1000);
		/* The conversion: 80 %, the reading: 20 % */
		File tmp = convert(file, step, monitor, program, command, 800);
		if (tmp == null) {
			return null;
		}
		try {
			monitor.subTask("Read the points");
			final int[] reported = { 800 };
			LasData data = LasReader.read(tmp, 0, (done, total) -> {
				int w = 800 + (int) (200 * done / Math.max(1, total));
				if (w > reported[0]) {
					monitor.worked(w - reported[0]);
					reported[0] = w;
				}
				return !monitor.isCanceled();
			});
			if (data != null) {
				/* The original file (the temporary file is deleted) */
				data.file = file;
				data.header = header;
				data.step = step;
				data.convertedBy = program;
			}
			return data;
		} finally {
			tmp.delete();
		}
	}

	/* The Rscript of the R of the preferences (or of the PATH), null if not found */
	private static String rscript() {
		String preferred = Bio7Plugin.getDefault().getPreferenceStore().getString(PreferenceConstants.PATH_R);
		String home = RLocator.resolveHome(preferred);
		return home == null ? null : RLocator.rscript(home);
	}

	/* The package location of Bio7 (preferences) in the library paths, like the console of Bio7 */
	private static String libraryPaths() {
		String location = Bio7Plugin.getDefault().getPreferenceStore().getString("InstallLocation");
		if (location == null || location.isBlank() || !new File(location.trim()).isDirectory()) {
			return "";
		}
		String path = location.trim().replace("\\", "/").replace("'", "\\'");
		return "try(.libPaths(c('" + path + "', .libPaths())), silent = TRUE); ";
	}

	private record Result(int exit, String output) {
	}

	/* Runs a process (the output of both streams); a canceled monitor ends it */
	private static Result run(List<String> command, IProgressMonitor monitor, Consumer<String> lines) {
		StringBuilder output = new StringBuilder();
		Process process;
		try {
			process = new ProcessBuilder(new ArrayList<>(command)).redirectErrorStream(true).start();
		} catch (IOException e) {
			return new Result(-1, e.getMessage());
		}
		Thread reader = new Thread(() -> {
			try (BufferedReader in = new BufferedReader(
					new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = in.readLine()) != null) {
					synchronized (output) {
						output.append(line).append('\n');
					}
					if (lines != null) {
						lines.accept(line);
					}
				}
			} catch (IOException e) {
				// the process ended
			}
		}, "Point cloud conversion output");
		reader.setDaemon(true);
		reader.start();
		try {
			while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
				if (monitor != null && monitor.isCanceled()) {
					process.destroyForcibly();
					return new Result(-1, "canceled");
				}
			}
			reader.join(2000);
		} catch (InterruptedException e) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			return new Result(-1, "interrupted");
		}
		synchronized (output) {
			return new Result(process.exitValue(), output.toString());
		}
	}

	private static String lastLine(String output, String prefix) {
		String found = null;
		for (String line : output.split("\n")) {
			if (line.startsWith(prefix)) {
				found = line.trim();
			}
		}
		return found;
	}

	/* The end of the output (the error message) */
	private static String tail(String output) {
		String t = output.trim();
		return t.length() > 400 ? "..." + t.substring(t.length() - 400) : t;
	}
}
