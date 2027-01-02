package com.eco.bio7.javapreferences;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maven helpers of the library preferences: parsing of pasted POM
 * dependencies, resolution of versions from properties, parent POMs and BOMs,
 * the latest version of an artifact and the modules of a group in a version.
 * Formerly the static part of the Maven download dialog (replaced by the Add
 * Libraries window).
 */
public final class MavenPom {

	private MavenPom() {
	}

	/**
	 * Helper class for parsed dependencies
	 */
	public static class SimpleDep {
		public final String groupId;
		public final String artifactId;
		public final String version;

		public SimpleDep(String g, String a, String v) {
			this.groupId = g;
			this.artifactId = a;
			this.version = v;
		}

		/**
		 * @return {@code true} if this dependency has a concrete, resolved version.
		 */
		public boolean hasVersion() {
			return version != null && !version.isEmpty() && !version.contains("${");
		}

		@Override
		public String toString() {
			String v = (version == null || version.isEmpty()) ? "(version required)" : version;
			return groupId + ":" + artifactId + ":" + v;
		}
	}

	// =========================================================================
	// PARSING METHODS
	// =========================================================================

	/**
	 * Parse Maven XML with property resolution.
	 * <p>
	 * Each {@code <dependency>} block is parsed independently. Only
	 * {@code <groupId>} and {@code <artifactId>} are mandatory; the
	 * {@code <version>} is optional so that POMs which inherit versions from a
	 * parent/BOM (e.g. {@code pom-scijava}) are still detected. Dependencies whose
	 * version is missing or is an unresolved {@code ${...}} property are returned
	 * with an empty version string. Use
	 * {@link #resolveDependencyVersions(String, java.util.List)} to fill those in
	 * from the parent POM chain / Maven Central.
	 * <p>
	 * Only the pasted POM's own {@code <properties>} are applied here (no network
	 * access), so this method is safe to call on the UI thread.
	 * {@code <dependencyManagement>} blocks are ignored so that BOM imports are not
	 * mistaken for real dependencies.
	 */
	public static java.util.List<SimpleDep> parseMavenXmlDependencies(String xml) {
		java.util.List<SimpleDep> result = new java.util.ArrayList<>();
		if (xml == null || xml.trim().isEmpty()) {
			return result;
		}

		// Extract the local <properties> (if any) for immediate resolution.
		java.util.Map<String, String> properties = extractProperties(xml);

		// Ignore <dependencyManagement> so managed entries are not treated as
		// real dependencies; only parse the "main" <dependencies> section(s).
		String scanXml = stripDependencyManagement(xml);

		// Grab each <dependency>...</dependency> block on its own so a missing
		// <version> in one block cannot make the whole match fail. The opening
		// tag may carry attributes/namespace prefixes.
		Pattern blockPattern = Pattern.compile("<dependency\\b[^>]*>([\\s\\S]*?)</dependency>",
				Pattern.CASE_INSENSITIVE);
		Matcher blockMatcher = blockPattern.matcher(scanXml);

		Pattern gidP = Pattern.compile("<groupId>\\s*([^<]+?)\\s*</groupId>", Pattern.CASE_INSENSITIVE);
		Pattern aidP = Pattern.compile("<artifactId>\\s*([^<]+?)\\s*</artifactId>", Pattern.CASE_INSENSITIVE);
		Pattern verP = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>", Pattern.CASE_INSENSITIVE);
		Pattern scopeP = Pattern.compile("<scope>\\s*([^<]+?)\\s*</scope>", Pattern.CASE_INSENSITIVE);

		while (blockMatcher.find()) {
			String block = blockMatcher.group(1);

			Matcher gm = gidP.matcher(block);
			Matcher am = aidP.matcher(block);
			Matcher vm = verP.matcher(block);
			Matcher sm = scopeP.matcher(block);

			if (!gm.find() || !am.find()) {
				continue; // groupId + artifactId are mandatory
			}

			// Skip non-runtime scopes (test/provided/system) and BOM imports.
			if (sm.find()) {
				String scope = sm.group(1).trim().toLowerCase();
				if (scope.equals("test") || scope.equals("provided") || scope.equals("system")
						|| scope.equals("import")) {
					continue;
				}
			}

			String gId = resolveProperties(gm.group(1).trim(), properties);
			String aId = resolveProperties(am.group(1).trim(), properties);

			String ver = "";
			if (vm.find()) {
				ver = resolveProperties(vm.group(1).trim(), properties);
				if (ver != null && ver.contains("${")) {
					ver = ""; // still unresolved -> resolve later
				}
			}

			if (gId != null && gId.contains("${")) {
				continue; // unresolved groupId -> nothing sensible to download
			}
			if (aId != null && aId.contains("${")) {
				continue; // unresolved artifactId -> skip
			}

			if ((ver == null || ver.isEmpty())) {
				System.out.println("[Maven Parse] No inline version for " + gId + ":" + aId
						+ " -> will resolve from parent POM / Maven Central");
			}

			result.add(new SimpleDep(gId, aId, ver == null ? "" : ver));
		}

		return result;
	}

	/**
	 * Fills in missing versions for the given dependencies using, in order:
	 * <ol>
	 * <li>the pasted POM's own {@code <properties>};</li>
	 * <li>the parent POM chain declared via {@code <parent>} in the pasted XML —
	 * walking every ancestor's {@code <properties>} and
	 * {@code <dependencyManagement>} (including {@code ${...}} placeholders and
	 * imported BOMs) exactly like Maven would. This yields the byte-for-byte
	 * versions a BOM such as {@code pom-scijava} pins;</li>
	 * <li>as a last resort, the latest release on Maven Central (via
	 * {@code maven-metadata.xml}).</li>
	 * </ol>
	 * Dependencies that already have a version are returned unchanged.
	 * <p>
	 * This performs network calls and MUST NOT be invoked on the UI thread.
	 *
	 * @param xml   the originally pasted POM XML (used to find {@code <parent>})
	 * @param deps  the dependencies parsed from {@code xml}
	 * @param repos repository base URLs to try, in order (see
	 *              {@link #getSelectedRepositories()})
	 */
	public static java.util.List<SimpleDep> resolveDependencyVersions(String xml, java.util.List<SimpleDep> deps,
			String[] repos) {
		java.util.List<SimpleDep> resolved = new java.util.ArrayList<>();

		// 1. Build ONE fully-merged property map: ancestors first, local last (local
		// wins).
		java.util.Map<String, String> properties = new java.util.HashMap<>();
		// Managed versions are collected RAW (may still contain ${...}) and are
		// only resolved once the full property map is assembled below.
		java.util.Map<String, String> managedRaw = new java.util.HashMap<>();

		String parentGroupId = extractXmlValueFromParent(xml, "groupId");
		String parentArtifactId = extractXmlValueFromParent(xml, "artifactId");
		String parentVersion = extractXmlValueFromParent(xml, "version");

		if (parentGroupId != null && parentArtifactId != null && parentVersion != null) {
			System.out.println("[Maven Parse] Pasted POM declares parent: " + parentGroupId + ":" + parentArtifactId
					+ ":" + parentVersion);
			properties.putAll(fetchPomPropertiesRecursively(parentGroupId, parentArtifactId, parentVersion, 0,
					new java.util.HashMap<>(), repos));
			managedRaw.putAll(fetchManagedDependencyVersionsRecursively(parentGroupId, parentArtifactId,
					parentVersion, 0, repos));
			System.out.println("[Maven Parse] Collected " + properties.size() + " properties and " + managedRaw.size()
					+ " managed-dependency entries from the parent chain.");
		} else {
			System.out.println("[Maven Parse] Pasted POM declares no <parent>; "
					+ "missing versions will use Maven Central latest.");
		}

		// BOM imports declared directly in the pasted XML's own
		// <dependencyManagement> (e.g. <scope>import</scope><type>pom</type>,
		// as with pom-scijava) must be followed too -- not just those inherited
		// via a <parent>. A bare <dependencyManagement>+<dependencies> fragment
		// with no enclosing <parent> relies entirely on this to pin versions.
		for (String[] bom : extractDirectBomImports(xml)) {
			System.out.println("[Maven Parse] Pasted POM imports BOM: " + bom[0] + ":" + bom[1] + ":" + bom[2]);
			properties.putAll(
					fetchPomPropertiesRecursively(bom[0], bom[1], bom[2], 0, new java.util.HashMap<>(), repos));
			managedRaw.putAll(fetchManagedDependencyVersionsRecursively(bom[0], bom[1], bom[2], 0, repos));
		}

		// Local <properties> and local <dependencyManagement> override the parent
		// chain.
		properties.putAll(extractProperties(xml));
		managedRaw.putAll(extractManagedDependencyVersions(xml));

		// 2. Now that ALL properties are known, resolve every managed version.
		java.util.Map<String, String> managedVersions = new java.util.HashMap<>();
		for (java.util.Map.Entry<String, String> e : managedRaw.entrySet()) {
			String v = resolveProperties(e.getValue(), properties);
			if (v != null && !v.contains("${")) {
				managedVersions.put(e.getKey(), v);
			} else {
				System.out.println("[Maven Parse] Managed entry " + e.getKey() + " has unresolved version '"
						+ e.getValue() + "' -> " + v);
			}
		}

		// Cache latest-version lookups so duplicates only hit the network once.
		java.util.Map<String, String> latestCache = new java.util.HashMap<>();

		for (SimpleDep dep : deps) {
			if (dep.hasVersion()) {
				resolved.add(dep);
				continue;
			}

			String key = dep.groupId + ":" + dep.artifactId;
			String ver = managedVersions.get(key);

			if (ver != null) {
				System.out.println("[Maven Parse] Managed version for " + key + ": " + ver);
			} else {
				// Fall back to the latest release on Maven Central.
				if (!latestCache.containsKey(key)) {
					latestCache.put(key, lookupLatestVersion(dep.groupId, dep.artifactId, repos));
				}
				String latest = latestCache.get(key);
				if (latest != null && !latest.isEmpty()) {
					ver = latest;
					System.out.println("[Maven Parse] Latest version for " + key + ": " + ver + " (BOM miss)");
				}
			}

			if (ver != null && !ver.isEmpty()) {
				resolved.add(new SimpleDep(dep.groupId, dep.artifactId, ver));
			} else {
				System.out.println("[Maven Parse] Could not resolve version for " + key);
				resolved.add(dep); // keep with empty version so the UI can flag it
			}
		}

		return resolved;
	}

	// -------------------------------------------------------------------------
	// Parent-POM / dependencyManagement walking (self-contained and static so it
	// can also resolve a *pasted* POM's ancestry).
	// -------------------------------------------------------------------------

	/**
	 * Recursively fetches and merges {@code <properties>} from the given POM and
	 * all of its ancestors. Ancestors are applied first so that closer POMs win.
	 */
	private static java.util.Map<String, String> fetchPomPropertiesRecursively(String groupId, String artifactId,
			String version, int depth, java.util.Map<String, java.util.Map<String, String>> cache, String[] repos) {

		String cacheKey = groupId + ":" + artifactId + ":" + version;
		if (cache.containsKey(cacheKey)) {
			return new java.util.HashMap<>(cache.get(cacheKey));
		}

		java.util.Map<String, String> properties = new java.util.HashMap<>();
		if (depth > 15) {
			return properties;
		}

		String pom = fetchPom(groupId, artifactId, version, repos);
		if (pom == null) {
			return properties;
		}

		String pGroupId = extractXmlValueFromParent(pom, "groupId");
		String pArtifactId = extractXmlValueFromParent(pom, "artifactId");
		String pVersion = extractXmlValueFromParent(pom, "version");

		if (pGroupId != null && pArtifactId != null && pVersion != null) {
			properties.putAll(
					fetchPomPropertiesRecursively(pGroupId, pArtifactId, pVersion, depth + 1, cache, repos));
		}

		properties.put("project.version", version);
		properties.put("project.groupId", groupId);
		properties.put("project.artifactId", artifactId);
		if (pVersion != null) {
			properties.put("project.parent.version", pVersion);
		}

		mergePropertiesFromPom(pom, properties);

		cache.put(cacheKey, new java.util.HashMap<>(properties));
		return properties;
	}

	/**
	 * Recursively collects RAW {@code <dependencyManagement>} versions (which may
	 * still contain {@code ${...}} placeholders) from the given POM and all of its
	 * ancestors and imported BOMs. Closer POMs win. The caller resolves the
	 * placeholders once the full property map is assembled.
	 */
	private static java.util.Map<String, String> fetchManagedDependencyVersionsRecursively(String groupId,
			String artifactId, String version, int depth, String[] repos) {

		java.util.Map<String, String> managedVersions = new java.util.HashMap<>();
		if (depth > 15) {
			return managedVersions;
		}

		String pom = fetchPom(groupId, artifactId, version, repos);
		if (pom == null) {
			return managedVersions;
		}

		String pGroupId = extractXmlValueFromParent(pom, "groupId");
		String pArtifactId = extractXmlValueFromParent(pom, "artifactId");
		String pVersion = extractXmlValueFromParent(pom, "version");

		if (pGroupId != null && pArtifactId != null && pVersion != null) {
			managedVersions.putAll(
					fetchManagedDependencyVersionsRecursively(pGroupId, pArtifactId, pVersion, depth + 1, repos));
		}

		// Imported BOMs (scope=import / type=pom) must be followed too.
		managedVersions.putAll(fetchImportedBomVersions(pom, depth, repos));

		managedVersions.putAll(extractManagedDependencyVersions(pom));
		return managedVersions;
	}

	/**
	 * Follows {@code <dependencyManagement>} entries with
	 * {@code <scope>import</scope>} (BOM imports) and merges their managed
	 * versions.
	 */
	private static java.util.Map<String, String> fetchImportedBomVersions(String pom, int depth, String[] repos) {
		java.util.Map<String, String> imported = new java.util.HashMap<>();
		if (depth > 15 || pom == null) {
			return imported;
		}

		for (String[] bom : extractDirectBomImports(pom)) {
			System.out.println("[Maven POM] Importing BOM: " + bom[0] + ":" + bom[1] + ":" + bom[2]);
			imported.putAll(fetchManagedDependencyVersionsRecursively(bom[0], bom[1], bom[2], depth + 1, repos));
		}
		return imported;
	}

	/**
	 * Finds BOM coordinates ({@code <scope>import</scope>} /
	 * {@code <type>pom</type>}) declared directly in the given POM/fragment's own
	 * top-level {@code <dependencyManagement>} -- as opposed to one inherited via a
	 * {@code <parent>}. This is what lets a bare
	 * {@code <dependencyManagement>+<dependencies>} fragment (no {@code <parent>})
	 * pin versions via a BOM such as {@code pom-scijava}.
	 * <p>
	 * BOM coordinates rarely use properties; if they do we cannot resolve them yet
	 * (properties not assembled at this point), so unresolved ones are skipped.
	 */
	private static java.util.List<String[]> extractDirectBomImports(String pom) {
		java.util.List<String[]> result = new java.util.ArrayList<>();
		String dmSection = extractSection(pom, "dependencyManagement");
		if (dmSection == null) {
			return result;
		}

		for (String dep : extractDependencyBlocks(dmSection)) {
			String scope = extractXmlValue(dep, "scope");
			String type = extractXmlValue(dep, "type");
			if (!"import".equalsIgnoreCase(scope) && !"pom".equalsIgnoreCase(type)) {
				continue;
			}

			String bomGroupId = extractXmlValue(dep, "groupId");
			String bomArtifactId = extractXmlValue(dep, "artifactId");
			String bomVersion = extractXmlValue(dep, "version");

			if (bomGroupId != null && bomArtifactId != null && bomVersion != null && !bomVersion.contains("${")) {
				result.add(new String[] { bomGroupId, bomArtifactId, bomVersion });
			}
		}
		return result;
	}

	/**
	 * Downloads a POM, trying each of {@code repos} in order; returns its text or
	 * {@code null} if none of them have it. Follows HTTP redirects (including
	 * http-&gt;https) and logs the outcome.
	 */
	private static String fetchPom(String groupId, String artifactId, String version, String[] repos) {
		String groupPath = groupId.replace('.', '/');
		String relativePath = "/" + groupPath + "/" + artifactId + "/" + version + "/" + artifactId + "-" + version
				+ ".pom";

		for (String repo : repos) {
			String pomUrl = repo + relativePath;
			try {
				String body = httpGet(pomUrl, 0);
				if (body == null) {
					continue;
				}
				System.out.println("[Maven POM] Fetched " + groupId + ":" + artifactId + ":" + version + " from " + repo
						+ " (" + body.length() + " chars)");
				return body;
			} catch (Exception e) {
				System.err.println("[Maven POM] Error fetching POM " + pomUrl + ": " + e.getMessage());
			}
		}
		System.err.println("[Maven POM] Failed to fetch parent/BOM POM " + groupId + ":" + artifactId + ":" + version
				+ " from any repository: " + relativePath);
		return null;
	}

	/**
	 * Performs an HTTP GET and returns the body text, following up to a handful of
	 * redirects manually (HttpURLConnection does not auto-follow across protocols
	 * such as http-&gt;https).
	 */
	private static String httpGet(String urlStr, int redirectDepth) throws Exception {
		if (redirectDepth > 5) {
			return null;
		}

		HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
		conn.setRequestMethod("GET");
		conn.setConnectTimeout(15000);
		conn.setReadTimeout(30000);
		conn.setInstanceFollowRedirects(true);
		conn.setRequestProperty("User-Agent", "Bio7/1.0");

		int code = conn.getResponseCode();

		if (code == HttpURLConnection.HTTP_MOVED_TEMP || code == HttpURLConnection.HTTP_MOVED_PERM
				|| code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
			String location = conn.getHeaderField("Location");
			conn.disconnect();
			if (location == null || location.isEmpty()) {
				return null;
			}
			return httpGet(location, redirectDepth + 1);
		}

		if (code != 200) {
			conn.disconnect();
			return null;
		}

		StringBuilder content = new StringBuilder();
		try (InputStream in = conn.getInputStream();
				BufferedReader reader = new BufferedReader(new InputStreamReader(in))) {
			String line;
			while ((line = reader.readLine()) != null) {
				content.append(line).append("\n");
			}
		} finally {
			conn.disconnect();
		}
		return content.toString();
	}

	/** Extracts the top-level {@code <properties>} from a POM into a fresh map. */
	private static java.util.Map<String, String> extractProperties(String xml) {
		java.util.Map<String, String> properties = new java.util.HashMap<>();
		mergePropertiesFromPom(xml, properties);
		return properties;
	}

	/**
	 * Merges the project-level {@code <properties>} of the given POM into
	 * {@code properties}.
	 * <p>
	 * NOTE: a POM may contain several {@code <properties>} elements — most notably
	 * tiny ones inside {@code <contributor>}/{@code <developer>} entries (e.g.
	 * {@code <properties><id>hinerm</id></properties>}). We must ignore those and
	 * use the real project-level block. Since the project properties block is by
	 * far the largest, we pick the longest {@code <properties>} section found in
	 * the document.
	 */
	private static void mergePropertiesFromPom(String xml, java.util.Map<String, String> properties) {
		if (xml == null) {
			return;
		}

		Matcher propsMatcher = Pattern
				.compile("<properties\\b[^>]*>([\\s\\S]*?)</properties>", Pattern.CASE_INSENSITIVE).matcher(xml);

		String bestSection = null;
		while (propsMatcher.find()) {
			String section = propsMatcher.group(1);
			if (bestSection == null || section.length() > bestSection.length()) {
				bestSection = section;
			}
		}

		if (bestSection == null) {
			return;
		}

		// Each simple property is <name>value</name>. Values here are plain text
		// (no nested elements) which covers all version properties in practice.
		Pattern propPattern = Pattern.compile("<([a-zA-Z0-9._\\-]+)>\\s*([^<]*?)\\s*</\\1>");
		Matcher propMatcher = propPattern.matcher(bestSection);
		int count = 0;
		while (propMatcher.find()) {
			String propName = propMatcher.group(1);
			String propValue = resolveProperties(propMatcher.group(2).trim(), properties);
			properties.put(propName, propValue);
			count++;
		}
		System.out.println("[Maven POM] Merged " + count + " properties (block length " + bestSection.length() + ").");
	}

	/**
	 * Extracts RAW {@code groupId:artifactId -> version} entries from the
	 * {@code <dependencyManagement>} section of the given POM. Versions are
	 * returned as-is (may contain {@code ${...}} placeholders); the caller is
	 * responsible for resolving them.
	 */
	private static java.util.Map<String, String> extractManagedDependencyVersions(String pom) {
		java.util.Map<String, String> managedVersions = new java.util.HashMap<>();
		if (pom == null) {
			return managedVersions;
		}

		String dmSection = extractSection(pom, "dependencyManagement");
		if (dmSection == null) {
			return managedVersions;
		}

		for (String dep : extractDependencyBlocks(dmSection)) {
			String depGroupId = extractXmlValue(dep, "groupId");
			String depArtifactId = extractXmlValue(dep, "artifactId");
			String depVersion = extractXmlValue(dep, "version"); // may be ${...}

			if (depGroupId != null && depArtifactId != null && depVersion != null && !depVersion.isEmpty()) {
				managedVersions.put(depGroupId + ":" + depArtifactId, depVersion);
			}
		}

		return managedVersions;
	}

	/**
	 * Returns the inner text of the first {@code <tag>...</tag>} section (tag may
	 * carry attributes), or {@code null} if absent.
	 */
	private static String extractSection(String xml, String tag) {
		if (xml == null) {
			return null;
		}
		Matcher m = Pattern.compile("<" + tag + "\\b[^>]*>([\\s\\S]*?)</" + tag + ">", Pattern.CASE_INSENSITIVE)
				.matcher(xml);
		return m.find() ? m.group(1) : null;
	}

	/**
	 * Splits a section of XML into the inner text of each
	 * {@code <dependency>...</dependency>} block (opening tag may carry
	 * attributes).
	 */
	private static java.util.List<String> extractDependencyBlocks(String xml) {
		java.util.List<String> blocks = new java.util.ArrayList<>();
		if (xml == null) {
			return blocks;
		}
		Matcher m = Pattern.compile("<dependency\\b[^>]*>([\\s\\S]*?)</dependency>", Pattern.CASE_INSENSITIVE)
				.matcher(xml);
		while (m.find()) {
			blocks.add(m.group(1));
		}
		return blocks;
	}

	/** Removes the {@code <dependencyManagement>} block from a POM string. */
	private static String stripDependencyManagement(String pom) {
		if (pom == null) {
			return "";
		}
		return Pattern
				.compile("<dependencyManagement\\b[^>]*>[\\s\\S]*?</dependencyManagement>", Pattern.CASE_INSENSITIVE)
				.matcher(pom).replaceAll("");
	}

	private static String extractXmlValueFromParent(String xml, String childTag) {
		String parentSection = extractSection(xml, "parent");
		if (parentSection == null) {
			return null;
		}
		return extractXmlValue(parentSection, childTag);
	}

	/**
	 * Returns the trimmed inner text of the first {@code <tagName>...</tagName>}
	 * element (tag may carry attributes), or {@code null} if absent.
	 */
	private static String extractXmlValue(String xml, String tagName) {
		if (xml == null) {
			return null;
		}
		Matcher m = Pattern
				.compile("<" + tagName + "\\b[^>]*>\\s*([^<]*?)\\s*</" + tagName + ">", Pattern.CASE_INSENSITIVE)
				.matcher(xml);
		if (m.find()) {
			String v = m.group(1).trim();
			return v.isEmpty() ? null : v;
		}
		return null;
	}

	/**
	 * Looks up the latest release version of an artifact on Maven Central by
	 * reading {@code maven-metadata.xml} (the legacy {@code search.maven.org}
	 * solrsearch API is deprecated/unreliable, so it is only used as a last-resort
	 * fallback). Returns {@code null} if nothing is found.
	 */
	public static String lookupLatestVersion(String groupId, String artifactId, String[] repos) {
		if (groupId == null || artifactId == null || groupId.isEmpty() || artifactId.isEmpty()) {
			return null;
		}

		// Preferred: maven-metadata.xml, tried against each of repos.
		String groupPath = groupId.replace('.', '/');
		String relativePath = "/" + groupPath + "/" + artifactId + "/maven-metadata.xml";
		for (String repo : repos) {
			try {
				String meta = httpGet(repo + relativePath, 0);
				if (meta == null) {
					continue;
				}
				// Prefer <release> (a stable version below a pre-release <release>), then <latest>, then the last <version> listed.
				String release = extractXmlValue(meta, "release");
				if (release != null) {
					return stableRelease(meta, release);
				}
				String latest = extractXmlValue(meta, "latest");
				if (latest != null) {
					return latest;
				}
				Matcher ver = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>").matcher(meta);
				String last = null;
				while (ver.find()) {
					last = ver.group(1).trim();
				}
				if (last != null) {
					return last;
				}
			} catch (Exception e) {
				System.err.println("[Maven Parse] maven-metadata lookup failed for " + groupId + ":" + artifactId
						+ " at " + repo + ": " + e.getMessage());
			}
		}

		// Fallback: legacy solrsearch (deprecated, may be flaky).
		try {
			String searchUrl = "https://search.maven.org/solrsearch/select?q=g:" + groupId + "+AND+a:" + artifactId
					+ "&rows=1&wt=json";
			String json = httpGet(searchUrl, 0);
			if (json != null) {
				Matcher latest = Pattern.compile("\"latestVersion\":\"([^\"]+)\"").matcher(json);
				if (latest.find()) {
					return latest.group(1);
				}
				Matcher v = Pattern.compile("\"v\":\"([^\"]+)\"").matcher(json);
				if (v.find()) {
					return v.group(1);
				}
			}
		} catch (Exception e) {
			System.err.println("[Maven Parse] solrsearch fallback failed for " + groupId + ":" + artifactId + ": "
					+ e.getMessage());
		}

		return null;
	}

	/*
	 * The release of the metadata, or the newest stable version below it if it
	 * is a pre-release (log4j-api: 3.0.0-beta2 -> 2.25.x): a dependency without a
	 * version should not become a milestone or beta. Versions above the release
	 * are not taken (old date versions like 20030203.000550 of commons-io).
	 */
	static String stableRelease(String metadata, String release) {
		if (!LibraryCatalog.preRelease(release)) {
			return release;
		}
		String best = null;
		Matcher ver = Pattern.compile("<version>\\s*([^<]+?)\\s*</version>").matcher(metadata);
		while (ver.find()) {
			String v = ver.group(1).trim();
			if (!LibraryCatalog.preRelease(v) && LibraryCatalog.Versions.compare(v, release) < 0
					&& (best == null || LibraryCatalog.Versions.compare(v, best) > 0)) {
				best = v;
			}
		}
		return best != null ? best : release;
	}

	/**
	 * Resolve property placeholders in a string.
	 */
	public static String resolveProperties(String value, java.util.Map<String, String> properties) {
		if (value == null)
			return null;

		String result = value;
		int maxIterations = 10;
		int iteration = 0;

		while (result.contains("${") && iteration < maxIterations) {
			String before = result;

			Pattern propPattern = Pattern.compile("\\$\\{([^}]+)\\}");
			Matcher propMatcher = propPattern.matcher(result);
			StringBuffer sb = new StringBuffer();

			while (propMatcher.find()) {
				String propName = propMatcher.group(1);
				String propValue = properties.get(propName);
				if (propValue != null) {
					propMatcher.appendReplacement(sb, Matcher.quoteReplacement(propValue));
				} else {
					propMatcher.appendReplacement(sb, Matcher.quoteReplacement(propMatcher.group(0)));
				}
			}
			propMatcher.appendTail(sb);
			result = sb.toString();

			if (result.equals(before))
				break;
			iteration++;
		}

		return result;
	}

	/**
	 * Search for artifacts with a specific version in a group.
	 */
	public static java.util.List<String[]> searchArtifactsWithVersion(String groupId, String version) {
		java.util.List<String[]> artifacts = new ArrayList<>();
		try {
			String searchUrl = "https://search.maven.org/solrsearch/select?q=g:" + groupId + "+AND+v:" + version
					+ "&core=gav&rows=200&wt=json";

			System.out.println("[Maven Search] Searching with version: " + searchUrl);

			HttpURLConnection conn = (HttpURLConnection) new URL(searchUrl).openConnection();
			conn.setRequestMethod("GET");
			conn.setConnectTimeout(10000);
			conn.setReadTimeout(10000);
			conn.setRequestProperty("User-Agent", "Bio7/1.0");

			if (conn.getResponseCode() == 200) {
				StringBuilder content = new StringBuilder();
				try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
					String line;
					while ((line = reader.readLine()) != null) {
						content.append(line);
					}
				}

				String json = content.toString();
				Pattern docPattern = Pattern.compile("\\{[^}]*\"a\":\"([^\"]+)\"[^}]*\"v\":\"([^\"]+)\"[^}]*\\}");
				Matcher matcher = docPattern.matcher(json);

				java.util.Set<String> foundArtifacts = new java.util.HashSet<>();

				while (matcher.find()) {
					String artifactIdFound = matcher.group(1);
					String artifactVersion = matcher.group(2);

					if (artifactVersion.equals(version) && !foundArtifacts.contains(artifactIdFound)) {
						foundArtifacts.add(artifactIdFound);
						artifacts.add(new String[] { groupId, artifactIdFound, version });
					}
				}
			}

		} catch (Exception e) {
			System.err.println("[Maven Search] Error: " + e.getMessage());
		}
		return artifacts;
	}
}
