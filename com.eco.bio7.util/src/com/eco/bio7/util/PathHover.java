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
package com.eco.bio7.util;

import java.io.File;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IFileEditorInput;

/**
 * A file or directory path in a string of an editor (R, Python): detected for
 * the hover, which offers a file and a directory dialog (the chosen path
 * replaces the string) and opens the file or directory (see
 * PathInformationControl).
 */
public final class PathHover {

	/**
	 * A path in a string of the editor: its text and position in the document and
	 * the file (relative paths resolved in the folder of the editor file, ~ in the
	 * home folder).
	 */
	public record PathString(String text, IDocument document, int offset, int length, File file) {
	}

	/* The extensions of a name without folders which is a path (else, e.g., "Sepal.Length" would be one) */
	private static final Set<String> EXTENSIONS = Set.of("csv", "tsv", "txt", "dat", "xlsx", "xls", "ods", "json", "xml", "yaml", "yml", "html",
			"htm", "md", "rmd", "qmd", "r", "rds", "rdata", "rda", "py", "ipynb", "pkl", "pickle", "npy", "npz", "h5", "hdf5", "nc", "parquet",
			"feather", "sqlite", "db", "png", "jpg", "jpeg", "tif", "tiff", "gif", "bmp", "svg", "pdf", "zip", "gz", "tar", "bz2", "shp", "gpkg",
			"geojson", "kml", "asc", "java", "js", "groovy", "bsh", "ijm", "flow", "obj", "stl", "gltf", "glb", "mp4", "wav", "log", "ini", "cfg");
	private static final Pattern URL = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
	private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:[\\\\/].*");
	private static final Pattern NAME_EXT = Pattern.compile("^[^\\s%{}<>|*?\"']+\\.([A-Za-z0-9]{1,8})$");

	private PathHover() {
	}

	/**
	 * The path of the string at the offset (the content between the quotes on the
	 * line) or null.
	 *
	 * @param doc    the document
	 * @param offset the offset of the hover
	 * @param base   the folder for relative paths (e.g., of the editor file) or null
	 */
	public static PathString at(IDocument doc, int offset, File base) {
		try {
			IRegion line = doc.getLineInformationOfOffset(offset);
			String text = doc.get(line.getOffset(), line.getLength());
			int pos = offset - line.getOffset();
			int start = pos, end = pos;
			while (start > 0 && text.charAt(start - 1) != '\'' && text.charAt(start - 1) != '"') {
				start--;
			}
			while (end < text.length() && text.charAt(end) != '\'' && text.charAt(end) != '"') {
				end++;
			}
			if (start == 0 || end >= text.length() || text.charAt(start - 1) != text.charAt(end) || end <= start) {
				return null;
			}
			String s = text.substring(start, end);
			File file = resolve(s, base);
			if (!isPath(s, file)) {
				return null;
			}
			return new PathString(s, doc, line.getOffset() + start, s.length(), file);
		} catch (BadLocationException e) {
			return null;
		}
	}

	/* A path: folders (/ or \), ~, a drive, or a name with a known extension or which exists */
	static boolean isPath(String s, File file) {
		if (s.isBlank() || s.length() > 500 || !s.strip().equals(s) || URL.matcher(s).matches()) {
			return false;
		}
		if (s.contains("/") || s.contains("\\") || s.startsWith("~") || DRIVE.matcher(s).matches()) {
			/* Not a regular expression or a format (e.g., "\\d+", "%s/%s") */
			return !s.matches(".*(\\\\[dDwWsSbB.+*?]|%[sdfi]|[\\^$]|\\(\\?).*") || (file != null && file.exists());
		}
		var m = NAME_EXT.matcher(s);
		return m.matches() && (EXTENSIONS.contains(m.group(1).toLowerCase(Locale.ROOT)) || file != null && file.exists());
	}

	/** The file of a path: ~ in the home folder, a relative path in the base folder. */
	public static File resolve(String path, File base) {
		String p = path;
		if (p.equals("~") || p.startsWith("~/") || p.startsWith("~\\")) {
			p = System.getProperty("user.home") + p.substring(1);
		}
		File f = new File(p);
		if (!f.isAbsolute() && base != null) {
			f = new File(base, p);
		}
		try {
			return f.getCanonicalFile();
		} catch (java.io.IOException e) {
			return f.getAbsoluteFile();
		}
	}

	/** The folder of the file of an editor input (for relative paths) or null. */
	public static File baseOf(IEditorInput input) {
		if (input instanceof IFileEditorInput fi && fi.getFile().getLocation() != null) {
			return fi.getFile().getLocation().toFile().getParentFile();
		}
		if (input instanceof org.eclipse.ui.IURIEditorInput ui && "file".equals(ui.getURI().getScheme())) {
			return new File(ui.getURI()).getParentFile();
		}
		return null;
	}
}
