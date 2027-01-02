/*******************************************************************************
 * Copyright (c) 2007-2027 M. Austenfeld
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 * Contributors:
 *     M. Austenfeld
 *******************************************************************************/
package com.eco.bio7.javapreferences;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * The catalogs of popular Java libraries (by default the repository
 * Bio7/java-libraries on GitHub, a copy is included for offline use), the
 * latest versions on Maven Central and the libraries already included in Bio7.
 */
final class LibraryCatalog {

	/** The default catalog. */
	static final String DEFAULT_URL = "https://raw.githubusercontent.com/Bio7/java-libraries/main/catalog.json";
	/** The preference (javaedit store) with further catalogs, one address or file per line. */
	static final String SOURCES_PREF = "JAVA_LIBRARY_CATALOGS";

	static final String MAVEN_CENTRAL = "https://repo1.maven.org/maven2";
	static final String SCIJAVA = "https://maven.scijava.org/content/groups/public";
	/** The search of the SciJava repository (Sonatype Nexus 3). */
	static final String SCIJAVA_SEARCH = "https://maven.scijava.org/service/rest/v1/search?repository=public&q=";
	/** Preferences: the repositories (true: used), Maven Central and SciJava. */
	static final String CENTRAL_PREF = "JAVA_LIBRARY_REPOSITORY_CENTRAL", SCIJAVA_PREF = "JAVA_LIBRARY_REPOSITORY_SCIJAVA";

	private static volatile boolean central = true, sciJava = true;

	/** The repositories to search and to download from, in this order. */
	static String[] repositories() {
		if (central && sciJava) {
			return new String[] { MAVEN_CENTRAL, SCIJAVA };
		}
		return new String[] { sciJava ? SCIJAVA : MAVEN_CENTRAL };
	}

	/** Sets the repositories (at least one; none means Maven Central). */
	static void setRepositories(boolean useCentral, boolean useSciJava) {
		central = useCentral || !useSciJava;
		sciJava = useSciJava;
	}

	static boolean usesCentral() {
		return central;
	}

	static boolean usesSciJava() {
		return sciJava;
	}

	private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();

	/** A library of a catalog. */
	record Entry(String id, String name, String category, String description, String groupId, String artifactId, String license, String homepage,
			String version, boolean natives, boolean dependencies, String repository, String origin) {

		String coordinates() {
			return groupId + ":" + artifactId;
		}

		/**
		 * The repositories to download from: Maven Central, SciJava as the fallback
		 * for artifacts which are not on Maven Central (e.g. imglib2-algorithm).
		 */
		String[] repositories() {
			return LibraryCatalog.repositories();
		}
	}

	/** The libraries of all catalogs and the problems (a catalog that couldn't be read). */
	record Result(List<Entry> entries, List<String> problems, String defaultFrom) {
	}

	private LibraryCatalog() {
	}

	/**
	 * Reads the default catalog (online, else the copy of the last download in
	 * the cache folder, else the copy included in Bio7) and the further catalogs
	 * of the preferences. Not in the UI thread.
	 */
	static Result load(Path cacheDir, List<String> sources) {
		List<Entry> entries = new ArrayList<>();
		List<String> problems = new ArrayList<>();
		Path cache = cacheDir != null ? cacheDir.resolve("java-libraries-catalog.json") : null;
		String text = null;
		String from;
		try {
			text = read(DEFAULT_URL);
			from = "online";
			if (cache != null) {
				try {
					Files.createDirectories(cacheDir);
					Files.writeString(cache, text, StandardCharsets.UTF_8);
				} catch (IOException e) {
					/* Only the cache */
				}
			}
		} catch (IOException | InterruptedException e) {
			from = null;
			if (cache != null && Files.isReadable(cache)) {
				try {
					text = Files.readString(cache, StandardCharsets.UTF_8);
					from = "the last download (offline)";
				} catch (IOException e2) {
					text = null;
				}
			}
			if (text == null) {
				try (InputStream in = LibraryCatalog.class.getResourceAsStream("java-libraries.json")) {
					text = in != null ? new String(in.readAllBytes(), StandardCharsets.UTF_8) : null;
					from = "the copy included in Bio7 (offline)";
				} catch (IOException e2) {
					text = null;
				}
			}
		}
		if (text != null) {
			try {
				entries.addAll(parse(text, DEFAULT_URL));
			} catch (IOException e) {
				problems.add("Default catalog: " + e.getMessage());
			}
		} else {
			problems.add("The default catalog could not be read.");
		}
		for (String s : sources) {
			if (s.isBlank() || s.strip().equals(DEFAULT_URL)) {
				continue;
			}
			try {
				for (Entry e : parse(read(s.strip()), s.strip())) {
					entries.removeIf(o -> o.coordinates().equals(e.coordinates()));
					entries.add(e);
				}
			} catch (IOException | InterruptedException e) {
				problems.add(s.strip() + ": " + e.getMessage());
			}
		}
		return new Result(entries, problems, from);
	}

	/** Reads a catalog from an address (https://...) or a file. */
	static String read(String location) throws IOException, InterruptedException {
		return read(location, 30);
	}

	/** Reads a catalog or an answer of a service, waiting at most seconds for an address. */
	static String read(String location, int seconds) throws IOException, InterruptedException {
		String l = location.strip();
		if (l.regionMatches(true, 0, "http://", 0, 7) || l.regionMatches(true, 0, "https://", 0, 8)) {
			HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(l)).timeout(Duration.ofSeconds(seconds)).header("User-Agent", "Bio7 library catalog").build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (r.statusCode() != 200) {
				throw new IOException("HTTP " + r.statusCode());
			}
			return r.body();
		}
		return Files.readString(Path.of(l.replaceFirst("^file:(//)?", "")), StandardCharsets.UTF_8);
	}

	static List<Entry> parse(String text, String origin) throws IOException {
		Object root = new Json(text).value();
		if (!(root instanceof Map<?, ?> m) || !(m.get("libraries") instanceof List<?> libs)) {
			throw new IOException("Not a library catalog (no list \"libraries\")");
		}
		List<Entry> entries = new ArrayList<>();
		for (Object o : libs) {
			if (o instanceof Map<?, ?> e && !str(e, "groupId").isEmpty() && !str(e, "artifactId").isEmpty()) {
				String name = str(e, "name").isEmpty() ? str(e, "artifactId") : str(e, "name");
				String id = str(e, "id").isEmpty() ? str(e, "groupId") + ":" + str(e, "artifactId") : str(e, "id");
				entries.add(new Entry(id, name, str(e, "category").isEmpty() ? "Other" : str(e, "category"), str(e, "description"), str(e, "groupId"),
						str(e, "artifactId"), str(e, "license"), str(e, "homepage"), str(e, "version"), Boolean.TRUE.equals(e.get("natives")),
						!Boolean.FALSE.equals(e.get("dependencies")), str(e, "repository"), origin));
			}
		}
		return entries;
	}

	private static String str(Map<?, ?> m, String key) {
		return m.get(key) instanceof String s ? s.strip() : "";
	}

	/**
	 * The latest release of a library (maven-metadata.xml of its repositories),
	 * or the pinned version of the catalog. Not in the UI thread.
	 */
	static String latestVersion(Entry e) throws IOException, InterruptedException {
		if (!e.version().isEmpty()) {
			return e.version();
		}
		IOException last = null;
		for (String repo : e.repositories()) {
			String url = repo + "/" + e.groupId().replace('.', '/') + "/" + e.artifactId() + "/maven-metadata.xml";
			try {
				String xml = read(url);
				Matcher m = Pattern.compile("<release>\\s*([^<]+?)\\s*</release>").matcher(xml);
				if (m.find()) {
					return m.group(1);
				}
				m = Pattern.compile("<latest>\\s*([^<]+?)\\s*</latest>").matcher(xml);
				if (m.find()) {
					return m.group(1);
				}
				String found = null;
				m = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>").matcher(xml);
				while (m.find()) {
					found = m.group(1);
				}
				if (found != null) {
					return found;
				}
			} catch (IOException ex) {
				last = ex;
			}
		}
		throw last != null ? last : new IOException("No version found");
	}

	/** A result of a search: the library and its latest version. */
	record Found(Entry entry, String latest) {
	}

	/** The categories of the results of the searches. */
	static final String SEARCH_CATEGORY = "Maven Central", SCIJAVA_CATEGORY = "SciJava repository";
	/** The longest wait for a search service (the search of Maven Central is slow at times). */
	static final int SEARCH_SECONDS = 8;

	/** A result of a search (not a library of a catalog). */
	static boolean searched(Entry e) {
		return SEARCH_CATEGORY.equals(e.category()) || SCIJAVA_CATEGORY.equals(e.category());
	}

	/**
	 * Searches the repositories (Maven Central, the SciJava repository) for
	 * libraries by a name or a part of the coordinates, at the same time. A term
	 * with hyphens or spaces without results is searched again without them
	 * (img-lib: imglib). Libraries of Maven Central come first, then those only
	 * in the SciJava repository. Not in the UI thread.
	 */
	static List<Found> search(String term, int rows) throws IOException, InterruptedException {
		return searchAll(term.strip(), rows);
	}

	/* A search, again without hyphens and spaces if it found nothing */
	private interface Search {
		List<Found> run(String term, int rows) throws IOException, InterruptedException;
	}

	private static List<Found> retried(Search search, String term, int rows) throws IOException, InterruptedException {
		List<Found> found = search.run(term, rows);
		String joined = term.replaceAll("[\\s\\-_]+", "");
		if (found.isEmpty() && !joined.equals(term) && joined.length() >= 3) {
			found = search.run(joined, rows);
		}
		return found;
	}

	private static List<Found> searchAll(String term, int rows) throws IOException, InterruptedException {
		java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
			Thread t = new Thread(r, "Library search");
			t.setDaemon(true);
			return t;
		});
		try {
			java.util.concurrent.Future<List<Found>> c = central ? pool.submit(() -> retried(LibraryCatalog::searchCentral, term, rows)) : null;
			java.util.concurrent.Future<List<Found>> j = sciJava ? pool.submit(() -> retried(LibraryCatalog::searchSciJava, term, rows)) : null;
			List<Found> result = new ArrayList<>();
			Exception first = null;
			java.util.Set<String> seen = new java.util.HashSet<>();
			for (java.util.concurrent.Future<List<Found>> f : java.util.Arrays.asList(c, j)) {
				if (f == null) {
					continue;
				}
				try {
					for (Found x : f.get()) {
						if (seen.add(x.entry().coordinates())) {
							result.add(x);
						}
					}
				} catch (java.util.concurrent.ExecutionException ex) {
					first = first != null ? first : (Exception) ex.getCause();
				}
			}
			if (result.isEmpty() && first != null) {
				throw first instanceof IOException io ? io : new IOException(first.getMessage(), first);
			}
			return result;
		} finally {
			pool.shutdownNow();
		}
	}

	/* The rank of a result: the artifact as searched, a group with a word of the search (org.jfree for jfreechart), the latest update */
	private static double[] rank(String term, String groupId, String artifactId, double time) {
		String t = term.toLowerCase(java.util.Locale.ROOT);
		String a = artifactId.toLowerCase(java.util.Locale.ROOT);
		boolean group = false;
		for (String part : groupId.toLowerCase(java.util.Locale.ROOT).split("[.\\-]")) {
			group |= part.length() >= 4 && !part.equals("com") && !part.equals("org") && t.contains(part);
		}
		return new double[] { a.equals(t) ? 0 : a.contains(t) || t.contains(a) ? 1 : 2, group ? 0 : 1, -time };
	}

	/* Maven Central (search.maven.org) */
	private static List<Found> searchCentral(String term, int rows) throws IOException, InterruptedException {
		String q = java.net.URLEncoder.encode(term, StandardCharsets.UTF_8);
		String json = read("https://search.maven.org/solrsearch/select?q=" + q + "&rows=" + rows + "&wt=json", SEARCH_SECONDS);
		if (json.isBlank() || !json.stripLeading().startsWith("{")) {
			throw new IOException("no answer from the search of Maven Central");
		}
		Object root = new Json(json).value();
		List<Found> found = new ArrayList<>();
		Map<Found, double[]> rank = new java.util.HashMap<>();
		if (root instanceof Map<?, ?> m && m.get("response") instanceof Map<?, ?> r && r.get("docs") instanceof List<?> docs) {
			for (Object o : docs) {
				if (o instanceof Map<?, ?> d && !str(d, "g").isEmpty() && !str(d, "a").isEmpty()) {
					String packaging = str(d, "p");
					int count = d.get("versionCount") instanceof Number n ? n.intValue() : 0;
					String description = str(d, "g") + ":" + str(d, "a") + (packaging.isEmpty() ? "" : ", " + packaging) + (count > 0 ? ", " + count + " versions" : "");
					Entry e = new Entry(str(d, "g") + ":" + str(d, "a"), str(d, "a"), SEARCH_CATEGORY, description, str(d, "g"), str(d, "a"), "", "", "", false, true, "",
							"Maven Central search");
					Found f = new Found(e, str(d, "latestVersion").isEmpty() ? null : str(d, "latestVersion"));
					found.add(f);
					double time = d.get("timestamp") instanceof Number ts ? ts.doubleValue() : 0;
					rank.put(f, rank(term, str(d, "g"), str(d, "a"), time));
				}
			}
		}
		found.sort((x, y) -> java.util.Arrays.compare(rank.get(x), rank.get(y)));
		return found;
	}

	/*
	 * The SciJava repository (Nexus search, one item per version, two pages);
	 * the latest versions from the metadata of the repository.
	 */
	private static List<Found> searchSciJava(String term, int rows) throws IOException, InterruptedException {
		Map<String, String[]> artifacts = new java.util.LinkedHashMap<>();
		String token = null;
		for (int page = 0; page < 2; page++) {
			String url = SCIJAVA_SEARCH + java.net.URLEncoder.encode(term, StandardCharsets.UTF_8)
					+ (token != null ? "&continuationToken=" + java.net.URLEncoder.encode(token, StandardCharsets.UTF_8) : "");
			Object root = new Json(read(url, SEARCH_SECONDS)).value();
			if (!(root instanceof Map<?, ?> m) || !(m.get("items") instanceof List<?> items)) {
				break;
			}
			for (Object o : items) {
				if (o instanceof Map<?, ?> d && !str(d, "group").isEmpty() && !str(d, "name").isEmpty()) {
					artifacts.putIfAbsent(str(d, "group") + ":" + str(d, "name"), new String[] { str(d, "group"), str(d, "name") });
				}
			}
			token = m.get("continuationToken") instanceof String t ? t : null;
			if (token == null || artifacts.size() >= rows) {
				break;
			}
		}
		List<String[]> list = new ArrayList<>(artifacts.values());
		list.sort((x, y) -> java.util.Arrays.compare(rank(term, x[0], x[1], 0), rank(term, y[0], y[1], 0)));
		if (list.size() > rows) {
			list = list.subList(0, rows);
		}
		/* The latest versions (metadata of the repository), at the same time */
		return list.parallelStream().map(ga -> {
			Entry e = new Entry(ga[0] + ":" + ga[1], ga[1], SCIJAVA_CATEGORY, ga[0] + ":" + ga[1] + ", in the SciJava repository", ga[0], ga[1], "", "",
					"", false, true, "", "SciJava repository search");
			String latest = null;
			try {
				String xml = read(SCIJAVA + "/" + ga[0].replace('.', '/') + "/" + ga[1] + "/maven-metadata.xml", SEARCH_SECONDS);
				Matcher r = Pattern.compile("<release>\\s*([^<]+?)\\s*</release>").matcher(xml);
				latest = r.find() ? r.group(1) : null;
			} catch (IOException | InterruptedException ex) {
				// the version is read when the library is selected
			}
			return new Found(e, latest);
		}).toList();
	}

	/** All versions of a library, the newest first. Not in the UI thread. */
	static List<String> versions(Entry e) throws IOException, InterruptedException {
		IOException last = null;
		/* The versions of all repositories (some versions are only in one of them) */
		List<String> versions = new ArrayList<>();
		for (String repo : e.repositories()) {
			try {
				String xml = read(repo + "/" + e.groupId().replace('.', '/') + "/" + e.artifactId() + "/maven-metadata.xml");
				Matcher m = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>").matcher(xml);
				while (m.find()) {
					/* No snapshot builds (only in the SciJava repository, with time stamps instead of the version) */
					if (!versions.contains(m.group(1)) && !m.group(1).toUpperCase(java.util.Locale.ROOT).endsWith("-SNAPSHOT")) {
						versions.add(m.group(1));
					}
				}
			} catch (IOException ex) {
				last = ex;
			}
		}
		if (versions.isEmpty()) {
			throw last != null ? last : new IOException("No versions found");
		}
		versions.sort((a, b) -> Versions.compare(b, a));
		return versions;
	}

	/** A pre-release (milestone, alpha, beta, release candidate, snapshot). */
	static boolean preRelease(String version) {
		return version.toLowerCase(java.util.Locale.ROOT).matches(".*[.\\-](m\\d+(\\.\\d+)*|milestone.*|alpha.*|beta.*|rc.*|cr.*|snapshot|ea.*|pre.*|preview.*|dev.*)$");
	}

	/* name-1.2.3.jar (also with a classifier after the version) */
	private static final Pattern JAR = Pattern.compile("(?:.*/)?([A-Za-z][\\w.]*?(?:-[A-Za-z][\\w.]*?)*)-(\\d[\\w.\\-]*?)\\.jar");

	/**
	 * The libraries included in Bio7: the JARs of the Bio7 bundles (name ->
	 * version) and the bundles of libraries (symbolic name -> version).
	 */
	static Map<String, String> bundled() {
		Map<String, String> found = new LinkedHashMap<>();
		Bundle own = FrameworkUtil.getBundle(LibraryCatalog.class);
		if (own == null || own.getBundleContext() == null) {
			return found;
		}
		for (Bundle b : own.getBundleContext().getBundles()) {
			String sn = b.getSymbolicName();
			if (sn == null) {
				continue;
			}
			if (sn.startsWith("com.eco.bio7")) {
				String cp = b.getHeaders().get("Bundle-ClassPath");
				if (cp == null) {
					continue;
				}
				for (String part : cp.split(",")) {
					Matcher m = JAR.matcher(part.strip());
					if (m.matches()) {
						/* The newest of several copies */
						found.merge(m.group(1), m.group(2), (a, c) -> Versions.isNewer(c, a) ? c : a);
					}
				}
			} else if (!sn.startsWith("org.eclipse") && !sn.startsWith("org.osgi")) {
				found.putIfAbsent(sn, b.getVersion().getMajor() + "." + b.getVersion().getMinor() + "." + b.getVersion().getMicro());
			}
		}
		return found;
	}

	/** The version of a catalog library included in Bio7, else null. */
	static String bundledVersion(Entry e, Map<String, String> bundled) {
		String v = bundled.get(e.artifactId());
		if (v == null) {
			v = bundled.get(e.groupId() + "." + e.artifactId());
		}
		if (v == null) {
			v = bundled.get(e.groupId());
		}
		if (v == null) {
			/* A bundle of a library, e.g. com.google.gson for com.google.code.gson:gson */
			for (Map.Entry<String, String> b : bundled.entrySet()) {
				if (b.getKey().endsWith("." + e.artifactId()) && b.getKey().startsWith(e.groupId().substring(0, Math.max(0, e.groupId().indexOf('.'))))) {
					return b.getValue();
				}
			}
		}
		return v;
	}

	/** Comparison of Maven versions (numbers numerically, a qualifier before the release). */
	static final class Versions {

		private Versions() {
		}

		static boolean isNewer(String a, String b) {
			return compare(a, b) > 0;
		}

		static int compare(String a, String b) {
			if (a == null || b == null) {
				return a == null ? (b == null ? 0 : -1) : 1;
			}
			String[] x = a.split("[.\\-]"), y = b.split("[.\\-]");
			for (int i = 0; i < Math.max(x.length, y.length); i++) {
				String p = i < x.length ? x[i] : null, q = i < y.length ? y[i] : null;
				if (p == null) {
					return qualifier(q) ? 1 : -1;
				}
				if (q == null) {
					return qualifier(p) ? -1 : 1;
				}
				boolean np = p.matches("\\d+"), nq = q.matches("\\d+");
				int c;
				if (np && nq) {
					c = new java.math.BigInteger(p).compareTo(new java.math.BigInteger(q));
				} else if (np != nq) {
					c = np ? 1 : -1;
				} else {
					c = p.compareToIgnoreCase(q);
				}
				if (c != 0) {
					return c;
				}
			}
			return 0;
		}

		/* A qualifier such as M2, beta, rc1 (before the release) */
		private static boolean qualifier(String s) {
			return !s.matches("\\d+");
		}
	}

	/* A small reader of JSON (objects as maps, arrays as lists, numbers as doubles) */
	static final class Json {
		private final String s;
		private int i;

		Json(String s) {
			this.s = s;
		}

		Object value() throws IOException {
			Object v = parse();
			skip();
			if (i < s.length()) {
				throw error("unexpected text");
			}
			return v;
		}

		private Object parse() throws IOException {
			skip();
			if (i >= s.length()) {
				throw error("unexpected end");
			}
			char c = s.charAt(i);
			switch (c) {
			case '{': {
				i++;
				Map<String, Object> m = new LinkedHashMap<>();
				skip();
				if (peek('}')) {
					return m;
				}
				do {
					skip();
					if (i >= s.length() || s.charAt(i) != '"') {
						throw error("a name expected");
					}
					String k = string();
					skip();
					expect(':');
					m.put(k, parse());
					skip();
				} while (peek(','));
				expect('}');
				return m;
			}
			case '[': {
				i++;
				List<Object> l = new ArrayList<>();
				skip();
				if (peek(']')) {
					return l;
				}
				do {
					l.add(parse());
					skip();
				} while (peek(','));
				expect(']');
				return l;
			}
			case '"':
				return string();
			case 't':
				word("true");
				return Boolean.TRUE;
			case 'f':
				word("false");
				return Boolean.FALSE;
			case 'n':
				word("null");
				return null;
			default:
				int start = i;
				while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
					i++;
				}
				try {
					return Double.parseDouble(s.substring(start, i));
				} catch (NumberFormatException e) {
					throw error("a value expected");
				}
			}
		}

		private String string() throws IOException {
			i++;
			StringBuilder b = new StringBuilder();
			while (i < s.length()) {
				char c = s.charAt(i++);
				if (c == '"') {
					return b.toString();
				}
				if (c == '\\') {
					if (i >= s.length()) {
						break;
					}
					char e = s.charAt(i++);
					switch (e) {
					case 'n' -> b.append('\n');
					case 't' -> b.append('\t');
					case 'r' -> b.append('\r');
					case 'b' -> b.append('\b');
					case 'f' -> b.append('\f');
					case 'u' -> {
						if (i + 4 > s.length()) {
							throw error("a broken \\u escape");
						}
						b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
						i += 4;
					}
					default -> b.append(e);
					}
				} else {
					b.append(c);
				}
			}
			throw error("an unterminated string");
		}

		private void word(String w) throws IOException {
			if (!s.startsWith(w, i)) {
				throw error("a value expected");
			}
			i += w.length();
		}

		private boolean peek(char c) {
			if (i < s.length() && s.charAt(i) == c) {
				i++;
				return true;
			}
			return false;
		}

		private void expect(char c) throws IOException {
			if (!peek(c)) {
				throw error("'" + c + "' expected");
			}
		}

		private void skip() {
			while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
				i++;
			}
		}

		private IOException error(String what) {
			return new IOException("JSON: " + what + " at position " + i);
		}
	}
}
