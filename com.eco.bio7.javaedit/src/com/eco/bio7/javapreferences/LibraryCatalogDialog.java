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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeColumn;
import org.eclipse.swt.widgets.TreeItem;

import com.eco.bio7.javaeditor.Bio7EditorPlugin;

/**
 * Adds Java libraries to the list of the preferences, with one input field:
 * empty, it shows the popular libraries of the catalogs (Bio7/java-libraries
 * and own catalogs); a name searches Maven Central and the SciJava repository; pasted coordinates
 * (group:artifact:version), Gradle lines or a pom.xml with dependencies are
 * recognized. The state of each library is shown (in the list, update
 * available, included in Bio7). Options (dependencies, native JARs, all modules
 * of a group) are in a collapsed section.
 */
final class LibraryCatalogDialog implements LibraryList.Actions {

	/** The preference page: the list of libraries and the downloads. */
	interface Host {
		/** The window while it is open (the parent of the dialogs of the host), null when closed. */
		void owner(Shell shell);

		/** The entries (paths) of the library list. */
		String[] listItems();

		/**
		 * Downloads a library (a job) and adds it to the list, replacing older
		 * versions if replace; done is called in the UI thread (true: added).
		 */
		void download(LibraryCatalog.Entry entry, String version, boolean replace, boolean dependencies, boolean natives, Predicate<String> skip,
				Consumer<Boolean> done);

		/**
		 * What a download would fetch, without a download (not in the UI thread):
		 * found gets each artifact in the order of the tree, skip (group:artifact)
		 * marks dependencies which are not fetched.
		 */
		void preview(String groupId, String artifactId, String version, boolean dependencies, boolean natives, Predicate<String> skip, Consumer<Node> found,
				BooleanSupplier cancelled);

		/** The JARs which came with a library (group:artifact:version -> paths), recorded at the download. */
		Map<String, List<String>> records();

		/** Downloads the libraries of a pasted text (versions resolved). */
		void downloadAll(List<MavenPom.SimpleDep> libraries, boolean dependencies, boolean natives, Consumer<Boolean> done);

		/** Downloads all modules of a group in a version. */
		void downloadGroup(String groupId, String version, boolean dependencies, boolean natives, Consumer<Boolean> done);

		/** Removes the paths from the list. */
		void remove(List<String> paths);

		/** The folder of the downloaded libraries (the Maven cache). */
		Path cacheDir();

		/** The platform for native JARs, e.g. macosx-arm64. */
		String platform();
	}

	/**
	 * An artifact of a download preview: a JAR (or the native JAR of the
	 * classifier) with its size, or a POM without a JAR, or a skipped
	 * dependency; depth 0 is the library itself.
	 */
	record Node(String groupId, String artifactId, String version, String classifier, int depth, long size, boolean pomOnly, boolean cached, boolean skipped) {
		String coordinates() {
			return groupId + ":" + artifactId;
		}
	}

	/* The category of the libraries of a pasted text */
	private static final String PASTED = "Recognized in the pasted text";
	/* group:artifact[:version], also in Gradle lines ('...' or "...") */
	private static final Pattern COORDINATES = Pattern.compile("([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.\\-]+)(?::([A-Za-z0-9_.\\-${}]+))?");

	private final Shell parent;
	private final Host host;
	private Shell shell;
	private LibraryList.Icons icons;
	private LibraryList list;
	private Text input, details;
	private Label message;
	private Combo versionCombo;
	private Button downloadButton, dependenciesCheck, nativesCheck, allModulesCheck, skipBundledCheck, sourcesButton, centralCheck, sciJavaCheck;
	private Tree tree;
	private Label treeSummary;
	/* The previews (key: coordinates, version and options), complete or in progress */
	private final Map<String, List<Node>> previews = new HashMap<>();
	private final Set<String> previewsDone = new HashSet<>();
	private String previewKey;
	private int previewToken;
	private Composite options;
	private Label optionsToggle, optionsIcon;
	private Button optionsButton;
	private final List<LibraryList.Row> catalogRows = new ArrayList<>();
	private final Map<String, String> latest = new HashMap<>();
	private final Map<String, String> errors = new HashMap<>();
	private final Map<String, List<String>> versions = new HashMap<>();
	private final Map<String, List<LibraryCatalog.Found>> searches = new HashMap<>();
	private Map<String, String> bundled = Map.of();
	private List<String> problems = List.of();
	private String catalogFrom;
	private boolean loaded, busy;
	/* The libraries of a pasted text (null: no paste) */
	private List<MavenPom.SimpleDep> pasted;
	private String pastedText, searching;
	private int searchToken;

	LibraryCatalogDialog(Shell parent, Host host) {
		this.parent = parent;
		this.host = host;
	}

	/** Opens the window and returns when it is closed. */
	void open() {
		shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		shell.setText("Add Libraries");
		Display display = shell.getDisplay();
		icons = new LibraryList.Icons(display);
		host.owner(shell);
		shell.addDisposeListener(e -> {
			icons.dispose();
			host.owner(null);
		});
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = layout.marginHeight = 10;
		layout.verticalSpacing = 6;
		shell.setLayout(layout);
		/* The input: search or paste */
		input = new Text(shell, SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
		input.setMessage("Search, or paste coordinates (group:artifact:version), Gradle lines or a pom.xml");
		input.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		input.addListener(SWT.Modify, e -> inputChanged());
		input.addListener(SWT.DefaultSelection, e -> {
			if (downloadButton.isEnabled()) {
				downloadSelected();
			}
		});
		message = new Label(shell, SWT.NONE);
		message.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		/* The libraries and the details */
		SashForm sash = new SashForm(shell, SWT.VERTICAL);
		sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		list = new LibraryList(sash, icons, this);
		SashForm lower = new SashForm(sash, SWT.HORIZONTAL);
		details = new Text(lower, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
		Composite deps = new Composite(lower, SWT.NONE);
		GridLayout dl = new GridLayout(1, false);
		dl.marginWidth = dl.marginHeight = 0;
		dl.verticalSpacing = 3;
		deps.setLayout(dl);
		treeSummary = new Label(deps, SWT.NONE);
		treeSummary.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		tree = new Tree(deps, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION);
		tree.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		tree.setHeaderVisible(true);
		String[] columns = { "Download", "Version", "Size", "Note" };
		int[] widths = { 190, 90, 70, 200 };
		for (int i = 0; i < columns.length; i++) {
			TreeColumn c = new TreeColumn(tree, i == 2 ? SWT.RIGHT : SWT.LEFT);
			c.setText(columns[i]);
			c.setWidth(widths[i]);
		}
		lower.setWeights(45, 55);
		sash.setWeights(60, 40);
		/* Options, collapsed */
		/* The expander: an icon and the summary of the options, both clickable */
		Composite expander = new Composite(shell, SWT.NONE);
		expander.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		GridLayout el = new GridLayout(2, false);
		el.marginWidth = el.marginHeight = 0;
		el.horizontalSpacing = 6;
		expander.setLayout(el);
		optionsIcon = new Label(expander, SWT.NONE);
		optionsIcon.setImage(icons.get("expand"));
		optionsToggle = new Label(expander, SWT.NONE);
		optionsToggle.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		for (Control c : new Control[] { expander, optionsIcon, optionsToggle }) {
			c.setCursor(display.getSystemCursor(SWT.CURSOR_HAND));
			c.setToolTipText("Show or hide the options (dependencies, native JARs, repositories)");
			c.addListener(SWT.MouseUp, e -> toggleOptions());
		}
		options = new Composite(shell, SWT.NONE);
		options.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		GridLayout ol = new GridLayout(1, false);
		ol.marginWidth = 14;
		ol.marginHeight = 0;
		ol.verticalSpacing = 3;
		options.setLayout(ol);
		dependenciesCheck = check(options, "Download dependencies (compile and runtime)", true);
		nativesCheck = check(options, "Download native JARs for " + host.platform() + " (where a library has them)", true);
		allModulesCheck = check(options, "Download all modules of the group of the selected library (same version)", false);
		skipBundledCheck = check(options, "Skip dependencies which are included in Bio7 (their classes are already available)", false);
		/* The repositories (searched, then the downloads in this order) */
		Composite repos = new Composite(options, SWT.NONE);
		GridLayout rl = new GridLayout(3, false);
		rl.marginWidth = rl.marginHeight = 0;
		repos.setLayout(rl);
		new Label(repos, SWT.NONE).setText("Repositories:");
		IPreferenceStore st = store();
		boolean useCentral = st == null || !st.contains(LibraryCatalog.CENTRAL_PREF) || st.getBoolean(LibraryCatalog.CENTRAL_PREF);
		boolean useSciJava = st == null || !st.contains(LibraryCatalog.SCIJAVA_PREF) || st.getBoolean(LibraryCatalog.SCIJAVA_PREF);
		LibraryCatalog.setRepositories(useCentral, useSciJava);
		centralCheck = check(repos, "Maven Central", LibraryCatalog.usesCentral());
		sciJavaCheck = check(repos, "SciJava repository", LibraryCatalog.usesSciJava());
		for (Button b : new Button[] { centralCheck, sciJavaCheck }) {
			b.addListener(SWT.Selection, e -> repositoriesChanged((Button) e.widget));
		}
		Label info = new Label(options, SWT.WRAP);
		info.setText("Both repositories: Maven Central first, then the SciJava repository. Files: " + host.cacheDir());
		GridData id = new GridData(SWT.FILL, SWT.CENTER, true, false);
		id.widthHint = 400;
		info.setLayoutData(id);
		setOptionsVisible(false);
		new Label(shell, SWT.SEPARATOR | SWT.HORIZONTAL).setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		/* Buttons */
		Composite bottom = new Composite(shell, SWT.NONE);
		bottom.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		GridLayout bl = new GridLayout(8, false);
		bl.marginWidth = bl.marginHeight = 0;
		bottom.setLayout(bl);
		Button folder = button(bottom, "Libraries Folder", "folder", "Open the folder of the downloaded libraries", () -> Program.launch(host.cacheDir().toString()));
		sourcesButton = button(bottom, "Sources...", "sources", "The catalogs of the popular libraries", this::editSources);
		optionsButton = new Button(bottom, SWT.TOGGLE);
		optionsButton.setText("Options");
		optionsButton.setToolTipText("Dependencies, native JARs, all modules of a group, skip of libraries included in Bio7, repositories (Maven Central, SciJava)");
		optionsButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		optionsButton.addListener(SWT.Selection, e -> {
			setOptionsVisible(optionsButton.getSelection());
			shell.layout(true, true);
		});
		new Label(bottom, SWT.NONE).setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		new Label(bottom, SWT.NONE).setText("Version:");
		versionCombo = new Combo(bottom, SWT.READ_ONLY);
		GridData vd = new GridData(SWT.FILL, SWT.CENTER, false, false);
		vd.widthHint = 150;
		versionCombo.setLayoutData(vd);
		versionCombo.addListener(SWT.Selection, e -> updateDownload());
		Button close = button(bottom, "Close", null, null, () -> shell.close());
		downloadButton = button(bottom, "Download", "install", null, this::downloadSelected);
		shell.setDefaultButton(downloadButton);
		for (Button b : new Button[] { dependenciesCheck, nativesCheck, allModulesCheck, skipBundledCheck }) {
			b.addListener(SWT.Selection, e -> {
				updateDownload();
				schedulePreview();
			});
		}
		versionCombo.addListener(SWT.Selection, e -> schedulePreview());
		equalWidth(sourcesButton, optionsButton, close);
		shell.setSize(920, 680);
		Rectangle p = parent.getBounds();
		shell.setLocation(p.x + Math.max(0, (p.width - 920) / 2), p.y + Math.max(0, (p.height - 680) / 2));
		fillList();
		shell.open();
		input.setFocus();
		refresh();
		while (!shell.isDisposed()) {
			if (!display.readAndDispatch()) {
				display.sleep();
			}
		}
	}

	private static Button check(Composite parent, String text, boolean selected) {
		Button b = new Button(parent, SWT.CHECK);
		b.setText(text);
		b.setSelection(selected);
		return b;
	}

	private void toggleOptions() {
		setOptionsVisible(!options.getVisible());
		shell.layout(true, true);
	}

	private void setOptionsVisible(boolean visible) {
		if (optionsButton != null && !optionsButton.isDisposed()) {
			optionsButton.setSelection(visible);
		}
		options.setVisible(visible);
		((GridData) options.getLayoutData()).exclude = !visible;
		optionsToggle.setText("Options: " + optionsSummary());
		optionsIcon.setImage(icons.get(visible ? "collapse" : "expand"));
	}

	/* At least one repository; the searches and versions again */
	private void repositoriesChanged(Button changed) {
		if (!centralCheck.getSelection() && !sciJavaCheck.getSelection()) {
			changed.setSelection(true);
			message("At least one repository is needed.");
			return;
		}
		LibraryCatalog.setRepositories(centralCheck.getSelection(), sciJavaCheck.getSelection());
		if (store() != null) {
			store().setValue(LibraryCatalog.CENTRAL_PREF, centralCheck.getSelection());
			store().setValue(LibraryCatalog.SCIJAVA_PREF, sciJavaCheck.getSelection());
		}
		searches.clear();
		versions.clear();
		previews.clear();
		previewsDone.clear();
		previewKey = null;
		inputChanged();
	}

	private static String repositoryNames() {
		return LibraryCatalog.usesCentral() && LibraryCatalog.usesSciJava() ? "Maven Central and the SciJava repository"
				: LibraryCatalog.usesSciJava() ? "the SciJava repository" : "Maven Central";
	}

	private String optionsSummary() {
		List<String> o = new ArrayList<>();
		if (!(LibraryCatalog.usesCentral() && LibraryCatalog.usesSciJava())) {
			o.add("only " + (LibraryCatalog.usesSciJava() ? "SciJava" : "Maven Central"));
		}
		o.add(dependenciesCheck.getSelection() ? "with dependencies" : "without dependencies");
		o.add(nativesCheck.getSelection() ? "native JARs" : "no native JARs");
		if (allModulesCheck.getSelection()) {
			o.add("all modules of the group");
		}
		if (skipBundledCheck.getSelection()) {
			o.add("skip what Bio7 includes");
		}
		return String.join(", ", o);
	}

	private Button button(Composite parent, String text, String icon, String tooltip, Runnable action) {
		Button b = new Button(parent, SWT.PUSH);
		b.setText(text);
		if (icon != null && icons.get(icon) != null) {
			b.setImage(icons.get(icon));
		}
		if (tooltip != null) {
			b.setToolTipText(tooltip);
		}
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		b.addListener(SWT.Selection, e -> action.run());
		return b;
	}

	private static void equalWidth(Button... buttons) {
		int width = 0;
		for (Button b : buttons) {
			width = Math.max(width, b.computeSize(SWT.DEFAULT, SWT.DEFAULT).x);
		}
		for (Button b : buttons) {
			((GridData) b.getLayoutData()).widthHint = width + 8;
		}
	}

	/* The preferences of the Java editor plugin, null outside of Bio7 (a test) */
	private static IPreferenceStore store() {
		return Bio7EditorPlugin.getDefault() != null ? Bio7EditorPlugin.getDefault().getPreferenceStore() : null;
	}

	private static List<String> sources() {
		String s = store() != null ? store().getString(LibraryCatalog.SOURCES_PREF) : null;
		return s == null || s.isBlank() ? List.of() : Arrays.stream(s.split("\\R")).map(String::strip).filter(x -> !x.isEmpty()).toList();
	}

	/* ---------------------------------------------------------------- input */

	/* What the text is: a paste (coordinates, Gradle, pom.xml), a search or nothing */
	private void inputChanged() {
		String raw = input.getText();
		if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
			/* A pasted text with several lines: one line in the field */
			input.setText(raw.replaceAll("\\s*\\R\\s*", " ").strip());
			input.setSelection(input.getText().length());
			return;
		}
		String text = raw.strip();
		pasted = null;
		pastedText = null;
		searchToken++;
		searching = null;
		if (text.contains("<dependency") || text.contains("<artifactId>")) {
			recognizeXml(text);
		} else if (isCoordinates(text)) {
			pasted = coordinates(text);
			pastedText = text;
			message(pasted.size() + (pasted.size() == 1 ? " library" : " libraries") + " recognized" + (pasted.stream().anyMatch(d -> !d.hasVersion()) ? " (the latest version where none is given)" : ""));
			resolveLatest(pasted);
		} else if (text.length() >= 3) {
			scheduleSearch(text);
		} else {
			message(text.isEmpty() ? "" : "Type at least 3 characters to search " + repositoryNames() + ".");
		}
		fillList();
	}

	/* Coordinates: one group:artifact[:version] without spaces, several lines, or Gradle lines */
	static boolean isCoordinates(String text) {
		if (!COORDINATES.matcher(text).find()) {
			return false;
		}
		if (!text.contains(" ")) {
			return true;
		}
		Matcher m = COORDINATES.matcher(text);
		int n = 0;
		while (m.find()) {
			n++;
		}
		return n >= 2 || text.matches("(?s).*\\b(implementation|api|compileOnly|runtimeOnly|testImplementation|compile)\\b.*");
	}

	/* group:artifact[:version] per match (Gradle lines, lists, one coordinate) */
	static List<MavenPom.SimpleDep> coordinates(String text) {
		Map<String, MavenPom.SimpleDep> found = new LinkedHashMap<>();
		Matcher m = COORDINATES.matcher(text);
		while (m.find()) {
			String g = m.group(1), a = m.group(2), v = m.group(3);
			if (!g.contains(".") && g.length() < 3 || g.matches("https?|file")) {
				continue; // e.g. "C:" of a path or an address
			}
			found.put(g + ":" + a, new MavenPom.SimpleDep(g, a, v == null ? "" : v));
		}
		return new ArrayList<>(found.values());
	}

	/* The latest versions of recognized libraries without a version (a thread) */
	private void resolveLatest(List<MavenPom.SimpleDep> deps) {
		List<MavenPom.SimpleDep> open = deps.stream().filter(d -> !d.hasVersion() && !latest.containsKey(d.groupId + ":" + d.artifactId)).toList();
		if (open.isEmpty()) {
			return;
		}
		Thread t = new Thread(() -> {
			for (MavenPom.SimpleDep d : open) {
				String v = null, error = null;
				try {
					v = LibraryCatalog.latestVersion(new LibraryCatalog.Entry(d.groupId + ":" + d.artifactId, d.artifactId, PASTED, "", d.groupId, d.artifactId, "", "", "",
							false, true, "", "pasted text"));
				} catch (Exception ex) {
					error = "not found";
				}
				String version = v, problem = error;
				Display display = shell.getDisplay();
				if (display.isDisposed()) {
					return;
				}
				display.asyncExec(() -> {
					if (shell.isDisposed()) {
						return;
					}
					if (version != null) {
						latest.put(d.groupId + ":" + d.artifactId, version);
					} else {
						errors.put(d.groupId + ":" + d.artifactId, problem);
					}
					if (pasted != null) {
						fillList();
					}
				});
			}
		}, "Latest versions");
		t.setDaemon(true);
		t.start();
	}

	/* A pom.xml: the dependencies, versions of properties, parents and BOMs resolved (a thread) */
	private void recognizeXml(String xml) {
		List<MavenPom.SimpleDep> parsed = MavenPom.parseMavenXmlDependencies(xml);
		if (parsed.isEmpty()) {
			message("No <dependency> recognized in the pasted text.");
			return;
		}
		pasted = parsed;
		pastedText = xml;
		if (parsed.stream().allMatch(MavenPom.SimpleDep::hasVersion)) {
			message(parsed.size() + (parsed.size() == 1 ? " dependency" : " dependencies") + " recognized");
			return;
		}
		message(parsed.size() + " dependencies recognized, resolving the versions (properties, parent POMs, BOMs)...");
		int token = searchToken;
		String[] repos = LibraryCatalog.repositories();
		Thread t = new Thread(() -> {
			List<MavenPom.SimpleDep> resolved = MavenPom.resolveDependencyVersions(xml, parsed, repos);
			Display d = shell.getDisplay();
			if (!d.isDisposed()) {
				d.asyncExec(() -> {
					if (shell.isDisposed() || token != searchToken || !xml.equals(pastedText)) {
						return;
					}
					pasted = resolved;
					long open = resolved.stream().filter(x -> !x.hasVersion()).count();
					message(resolved.size() + " dependencies recognized" + (open > 0 ? ", " + open + " without a version (the latest is taken)" : ", versions resolved"));
					resolveLatest(resolved);
					fillList();
				});
			}
		}, "Resolve pasted dependencies");
		t.setDaemon(true);
		t.start();
	}

	/* The search of the repositories after a pause in typing */
	private void scheduleSearch(String text) {
		String key = text.toLowerCase(Locale.ROOT);
		if (searches.containsKey(key)) {
			message(resultsMessage(text));
			return;
		}
		int token = searchToken;
		searching = text;
		message("Searching " + repositoryNames() + "...");
		shell.getDisplay().timerExec(450, () -> {
			if (shell.isDisposed() || token != searchToken) {
				return;
			}
			Thread t = new Thread(() -> {
				List<LibraryCatalog.Found> found;
				String problem = null;
				try {
					found = LibraryCatalog.search(text, 25);
				} catch (Exception ex) {
					found = List.of();
					problem = ex.getMessage() != null ? ex.getMessage() : ex.toString();
				}
				List<LibraryCatalog.Found> result = found;
				String error = problem;
				Display d = shell.getDisplay();
				if (!d.isDisposed()) {
					d.asyncExec(() -> {
						if (shell.isDisposed()) {
							return;
						}
						if (error == null) {
							searches.put(key, result);
						}
						if (token == searchToken) {
							searching = null;
							message(error == null ? resultsMessage(text)
									: error.contains("timed out") || error.contains("Timeout")
											? "The search is slow (no answer in " + LibraryCatalog.SEARCH_SECONDS
													+ " s). Coordinates (group:artifact:version) can be pasted directly."
											: "The repositories could not be searched: " + error);
							fillList();
						}
					});
				}
			}, "Search the repositories");
			t.setDaemon(true);
			t.start();
		});
	}

	private String resultsMessage(String text) {
		List<LibraryCatalog.Found> f = searches.get(text.toLowerCase(Locale.ROOT));
		int n = f == null ? 0 : f.size();
		return n == 0 ? "Nothing found in " + repositoryNames() + " for \"" + text + "\"" : n + (n == 1 ? " result" : " results") + " in " + repositoryNames();
	}

	private void message(String text) {
		if (message != null && !message.isDisposed()) {
			message.setText(text);
		}
	}

	/* ---------------------------------------------------------------- catalogs */

	/* Reads the catalogs and the latest versions (a thread), then shows them */
	private void refresh() {
		List<String> sources = sources();
		Path cache = host.cacheDir();
		Thread t = new Thread(() -> {
			LibraryCatalog.Result result = LibraryCatalog.load(cache, sources);
			Map<String, String> inBio7 = LibraryCatalog.bundled();
			Display display = shell.getDisplay();
			if (display.isDisposed()) {
				return;
			}
			display.asyncExec(() -> {
				if (shell.isDisposed()) {
					return;
				}
				catalogRows.clear();
				for (LibraryCatalog.Entry e : result.entries()) {
					catalogRows.add(new LibraryList.Row(e));
				}
				bundled = inBio7;
				problems = result.problems();
				catalogFrom = result.defaultFrom();
				loaded = true;
				fillList();
			});
			for (LibraryCatalog.Entry e : result.entries()) {
				String v = null, error = null;
				try {
					v = LibraryCatalog.latestVersion(e);
				} catch (Exception ex) {
					error = ex.getMessage() != null ? ex.getMessage() : ex.toString();
				}
				String version = v, problem = error;
				if (display.isDisposed()) {
					return;
				}
				display.asyncExec(() -> {
					if (version != null) {
						latest.put(e.coordinates(), version);
					} else {
						errors.put(e.coordinates(), problem);
					}
				});
			}
			display.asyncExec(() -> {
				if (!shell.isDisposed()) {
					fillList();
				}
			});
		}, "Java library catalog");
		t.setDaemon(true);
		t.start();
	}

	/* ---------------------------------------------------------------- list */

	/* The state of a row from the list of the preferences */
	private void state(LibraryList.Row row, String[] items) {
		LibraryCatalog.Entry e = row.entry;
		if (latest.containsKey(e.coordinates())) {
			row.latest = latest.get(e.coordinates());
		}
		row.error = row.latest == null ? errors.get(e.coordinates()) : null;
		row.bundled = LibraryCatalog.bundledVersion(e, bundled);
		row.listed = null;
		row.paths.clear();
		String pattern = "/" + e.groupId().replace('.', '/') + "/" + e.artifactId() + "/";
		for (String item : items) {
			String n = item.replace('\\', '/');
			int i = repositoryPath(n, pattern);
			if (i < 0) {
				continue;
			}
			String rest = n.substring(i + pattern.length());
			int slash = rest.indexOf('/');
			if (slash <= 0) {
				continue;
			}
			String v = rest.substring(0, slash);
			row.paths.add(item);
			if (row.listed == null || LibraryCatalog.Versions.isNewer(v, row.listed)) {
				row.listed = v;
			}
		}
	}

	/*
	 * The position of group/artifact/ directly below the root of a Maven
	 * repository (the Maven cache of Bio7 or ~/.m2/repository), else -1 (not
	 * org/jfree/jfreechart for the group jfree)
	 */
	static int repositoryPath(String path, String pattern) {
		for (String root : new String[] { "/.maven-cache", "/repository" }) {
			int i = path.indexOf(root + pattern);
			if (i >= 0) {
				return i + root.length();
			}
		}
		return -1;
	}

	private void fillList() {
		if (list == null || list.control().isDisposed()) {
			return;
		}
		String[] items = host.listItems();
		List<LibraryList.Row> rows = new ArrayList<>();
		String text = input.getText().strip();
		String empty;
		if (pasted != null) {
			for (MavenPom.SimpleDep d : pasted) {
				LibraryCatalog.Entry known = catalogEntry(d.groupId + ":" + d.artifactId);
				LibraryCatalog.Entry e = new LibraryCatalog.Entry(d.groupId + ":" + d.artifactId, known != null ? known.name() : d.artifactId, PASTED,
						known != null ? known.description() : d.groupId + ":" + d.artifactId, d.groupId, d.artifactId, known != null ? known.license() : "",
						known != null ? known.homepage() : "", d.hasVersion() ? d.version : "", known != null && known.natives(), true, "", "pasted text");
				LibraryList.Row row = new LibraryList.Row(e);
				if (d.hasVersion()) {
					row.latest = d.version;
				}
				rows.add(row);
			}
			empty = "Nothing recognized in the pasted text.";
		} else {
			String query = text.toLowerCase(Locale.ROOT);
			Set<String> coordinates = new HashSet<>();
			for (LibraryList.Row row : catalogRows) {
				LibraryCatalog.Entry e = row.entry;
				String all = (e.name() + " " + e.description() + " " + e.category() + " " + e.coordinates() + " " + e.license()).toLowerCase(Locale.ROOT);
				if (query.isEmpty() || all.contains(query)) {
					rows.add(row);
					coordinates.add(e.coordinates());
				}
			}
			List<LibraryCatalog.Found> found = query.length() >= 3 ? searches.get(query) : null;
			if (found != null) {
				for (LibraryCatalog.Found f : found) {
					if (coordinates.add(f.entry().coordinates())) {
						LibraryList.Row row = new LibraryList.Row(f.entry());
						row.latest = f.latest();
						rows.add(row);
					}
				}
			}
			empty = !loaded ? "Reading the catalogs..." : searching != null ? "Searching " + repositoryNames() + "..." : query.isEmpty() ? "No libraries in the catalogs. Check \"Sources...\"." : "No libraries match.";
		}
		for (LibraryList.Row row : rows) {
			state(row, items);
		}
		list.show(rows, empty);
		list.setEnabled(!busy);
		updateDownload();
	}

	private LibraryCatalog.Entry catalogEntry(String coordinates) {
		for (LibraryList.Row r : catalogRows) {
			if (r.entry.coordinates().equals(coordinates)) {
				return r.entry;
			}
		}
		return null;
	}

	@Override
	public void selected(LibraryList.Row row) {
		showDetails(row);
		if (versionCombo == null || versionCombo.isDisposed()) {
			return;
		}
		versionCombo.removeAll();
		if (row != null && pasted == null) {
			String key = row.entry.coordinates();
			if (versions.containsKey(key)) {
				fillVersions(row, versions.get(key));
			} else {
				String v = row.latest != null ? row.latest : row.listed;
				if (v != null) {
					versionCombo.add(v);
					versionCombo.select(0);
				}
				Thread t = new Thread(() -> {
					List<String> all;
					try {
						all = LibraryCatalog.versions(row.entry);
					} catch (Exception ex) {
						all = null;
					}
					List<String> result = all;
					Display d = shell.getDisplay();
					if (result != null && !d.isDisposed()) {
						d.asyncExec(() -> {
							if (shell.isDisposed()) {
								return;
							}
							versions.put(key, result);
							/* The index of the search may be behind: the latest release of the repository */
							if (LibraryCatalog.searched(row.entry) && !result.isEmpty() && !latest.containsKey(key)) {
								latest.put(key, result.stream().filter(x -> !LibraryCatalog.preRelease(x)).findFirst().orElse(result.get(0)));
								fillList();
								return;
							}
							if (list.selected() != null && list.selected().entry.coordinates().equals(key)) {
								fillVersions(list.selected(), result);
							}
						});
					}
				}, "Versions of " + key);
				t.setDaemon(true);
				t.start();
			}
		}
		updateDownload();
		schedulePreview();
	}

	/* The versions, the latest release selected (pre-releases marked) */
	private void fillVersions(LibraryList.Row row, List<String> all) {
		versionCombo.removeAll();
		String select = row.latest != null ? row.latest : all.stream().filter(v -> !LibraryCatalog.preRelease(v)).findFirst().orElse(all.isEmpty() ? null : all.get(0));
		int index = 0;
		for (int i = 0; i < all.size(); i++) {
			String v = all.get(i);
			versionCombo.add(v + (LibraryCatalog.preRelease(v) ? "  (pre-release)" : "") + (v.equals(row.listed) ? "  (in the list)" : ""));
			if (v.equals(select)) {
				index = i;
			}
		}
		if (!all.isEmpty()) {
			versionCombo.select(index);
		}
		updateDownload();
		schedulePreview();
	}

	private String selectedVersion() {
		int i = versionCombo.getSelectionIndex();
		if (i < 0) {
			return null;
		}
		String v = versionCombo.getItem(i);
		int space = v.indexOf("  (");
		return space > 0 ? v.substring(0, space) : v;
	}

	/* The text and state of the button Download */
	private void updateDownload() {
		if (downloadButton == null || downloadButton.isDisposed()) {
			return;
		}
		String text;
		boolean possible;
		if (pasted != null) {
			text = "Download " + pasted.size() + (pasted.size() == 1 ? " Library" : " Libraries");
			possible = !pasted.isEmpty();
			versionCombo.setEnabled(false);
		} else {
			LibraryList.Row row = list.selected();
			String v = selectedVersion();
			versionCombo.setEnabled(row != null && versionCombo.getItemCount() > 0);
			possible = row != null && v != null;
			if (possible && allModulesCheck.getSelection()) {
				text = "Download All of " + row.entry.groupId();
			} else if (possible && row.listed != null && !v.equals(row.listed)) {
				text = (LibraryCatalog.Versions.isNewer(v, row.listed) ? "Update to " : "Replace with ") + v;
			} else if (possible && v.equals(row.listed)) {
				text = "Download Again";
			} else {
				text = "Download";
			}
		}
		downloadButton.setText(text);
		downloadButton.setEnabled(possible && !busy);
		optionsToggle.setText("Options: " + optionsSummary());
		downloadButton.getParent().layout(true);
		optionsToggle.getParent().layout(true);
	}

	private void showDetails(LibraryList.Row row) {
		if (details == null || details.isDisposed()) {
			return;
		}
		StringBuilder b = new StringBuilder();
		if (row == null) {
			if (pasted != null) {
				b.append("The libraries of the pasted text. Download adds all of them (with the options below) to the list of the preferences.\n");
			} else {
				b.append("Popular Java libraries and the search of the repositories. Select a library for the details and a version.\n\n");
				b.append("Type a name to search Maven Central and the SciJava repository (see Options), or paste coordinates (group:artifact:version), Gradle lines or a pom.xml with <dependencies>.\n");
				b.append("Download adds the library (with its dependencies and the native JARs for this platform, see Options) to the list of the preferences. ");
				b.append("Press OK or Apply in the preferences to keep the changes.\n\n");
				b.append("Default catalog: ").append(LibraryCatalog.DEFAULT_URL);
				if (catalogFrom != null) {
					b.append(" (read from ").append(catalogFrom).append(")");
				}
				b.append('\n');
				for (String s : sources()) {
					b.append("Catalog: ").append(s).append('\n');
				}
				for (String p : problems) {
					b.append("Problem: ").append(p).append('\n');
				}
			}
		} else {
			LibraryCatalog.Entry e = row.entry;
			b.append(e.name()).append('\n');
			if (!e.description().isEmpty() && !e.description().equals(e.coordinates())) {
				b.append(e.description()).append('\n');
			}
			b.append('\n');
			b.append("Maven: ").append(e.coordinates()).append('\n');
			b.append("Latest version: ").append(row.latest != null ? row.latest : row.error != null ? "not available (" + row.error + ")" : "checking...").append('\n');
			if (row.listed != null) {
				b.append("In the list: ").append(row.listed).append(row.canUpdate() ? " (update available)" : "").append('\n');
				for (String p : row.paths) {
					b.append("  ").append(p).append('\n');
				}
			}
			if (row.bundled != null) {
				b.append("Included in Bio7: ").append(row.bundled).append(" (already available, a download is only needed for another version)\n");
			}
			if (!e.license().isEmpty()) {
				b.append("License: ").append(e.license()).append('\n');
			}
			if (!e.homepage().isEmpty()) {
				b.append("Homepage: ").append(e.homepage()).append('\n');
			}
			b.append("From: ").append(e.origin()).append('\n');
		}
		details.setText(b.toString());
	}

	/* ---------------------------------------------------------------- actions */

	private boolean dependencies(LibraryCatalog.Entry e) {
		return dependenciesCheck.getSelection() && e.dependencies();
	}

	/* The button Download: the pasted libraries, or the selected library in the selected version */
	private void downloadSelected() {
		if (busy) {
			return;
		}
		if (pasted != null) {
			if (pasted.isEmpty()) {
				return;
			}
			List<MavenPom.SimpleDep> all = new ArrayList<>();
			List<String> missing = new ArrayList<>();
			for (MavenPom.SimpleDep d : pasted) {
				String v = d.hasVersion() ? d.version : latest.get(d.groupId + ":" + d.artifactId);
				if (v == null) {
					missing.add(d.groupId + ":" + d.artifactId);
				} else {
					all.add(new MavenPom.SimpleDep(d.groupId, d.artifactId, v));
				}
			}
			if (!missing.isEmpty() && !confirm("Libraries Without a Version", "No version was found for:\n" + String.join("\n", missing)
					+ (all.isEmpty() ? "\n\nNothing can be downloaded." : "\n\nDownload the other " + all.size() + " libraries?"))) {
				return;
			}
			if (all.isEmpty()) {
				return;
			}
			setBusy(true, "Downloading " + all.size() + (all.size() == 1 ? " library..." : " libraries..."));
			host.downloadAll(all, dependenciesCheck.getSelection(), nativesCheck.getSelection(), this::finished);
			return;
		}
		LibraryList.Row row = list.selected();
		String v = selectedVersion();
		if (row == null || v == null) {
			return;
		}
		if (allModulesCheck.getSelection()) {
			setBusy(true, "Downloading all modules of " + row.entry.groupId() + " " + v + "...");
			host.downloadGroup(row.entry.groupId(), v, dependenciesCheck.getSelection(), nativesCheck.getSelection(), this::finished);
			return;
		}
		if (row.listed == null && row.bundled != null && !bundledConfirmed(row, v)) {
			return;
		}
		run(row, v, row.listed != null && !v.equals(row.listed));
	}

	private boolean bundledConfirmed(LibraryList.Row row, String version) {
		return confirm("Already Included in Bio7", row.entry.name() + " " + row.bundled
				+ " is already included in Bio7 and can be used without a download.\n\nA second version on the classpath can cause errors which are hard to find (classes of two versions). Download "
				+ version + " anyway?");
	}

	@Override
	public void download(LibraryList.Row row) {
		if (pasted != null) {
			/* A single library of the pasted text */
			String v = row.latest;
			if (v == null) {
				return;
			}
			run(row, v, row.listed != null && !v.equals(row.listed));
			return;
		}
		String v = row.latest;
		if (v == null) {
			return;
		}
		if (row.bundled != null && !bundledConfirmed(row, v)) {
			return;
		}
		run(row, v, false);
	}

	@Override
	public void update(LibraryList.Row row) {
		run(row, row.latest, true);
	}

	private void run(LibraryList.Row row, String version, boolean replace) {
		setBusy(true, "Downloading " + row.entry.name() + " " + version + "...");
		host.download(row.entry, version, replace, dependencies(row.entry), nativesCheck.getSelection(), skip(), this::finished);
	}

	private void finished(boolean ok) {
		if (shell.isDisposed()) {
			return;
		}
		setBusy(false, ok ? "Added to the list. Press OK or Apply in the preferences to keep it." : "Nothing was added (see the download log).");
		/* The sizes changed (now in the cache) */
		previews.clear();
		previewsDone.clear();
		previewKey = null;
		fillList();
		schedulePreview();
	}

	private void setBusy(boolean value, String status) {
		busy = value;
		if (status != null) {
			message(status);
		}
		list.setEnabled(!value);
		input.setEnabled(!value);
		sourcesButton.setEnabled(!value);
		updateDownload();
	}

	/* ---------------------------------------------------------------- preview */

	/* Dependencies included in Bio7 (group:artifact), if they are to be skipped */
	private Predicate<String> skip() {
		if (!skipBundledCheck.getSelection()) {
			return null;
		}
		Map<String, String> inBio7 = bundled;
		return key -> {
			int i = key.indexOf(':');
			return i > 0 && LibraryCatalog.bundledVersion(entry(key.substring(0, i), key.substring(i + 1)), inBio7) != null;
		};
	}

	private static LibraryCatalog.Entry entry(String groupId, String artifactId) {
		return new LibraryCatalog.Entry(groupId + ":" + artifactId, artifactId, "", "", groupId, artifactId, "", "", "", false, true, "", "");
	}

	/* The preview of the selected library in the selected version with the options (after a pause) */
	private void schedulePreview() {
		if (tree == null || tree.isDisposed()) {
			return;
		}
		LibraryList.Row row = list.selected();
		String v = selectedVersion();
		if (pasted != null || row == null || v == null || allModulesCheck.getSelection()) {
			previewKey = null;
			previewToken++;
			tree.removeAll();
			treeSummary.setText(pasted != null ? "The preview shows the download of a single library (select it in the list)."
					: allModulesCheck.getSelection() ? "No preview for all modules of a group." : "Select a library to see what is downloaded.");
			return;
		}
		boolean deps = dependencies(row.entry), natives = nativesCheck.getSelection();
		Predicate<String> skip = skip();
		String key = row.entry.coordinates() + ":" + v + "|" + deps + natives + (skip != null);
		if (key.equals(previewKey)) {
			return;
		}
		previewKey = key;
		int token = ++previewToken;
		if (previews.containsKey(key)) {
			renderPreview(key);
			if (previewsDone.contains(key)) {
				return;
			}
		}
		tree.removeAll();
		treeSummary.setText("Resolving the dependencies...");
		shell.getDisplay().timerExec(350, () -> {
			if (shell.isDisposed() || token != previewToken || previews.containsKey(key)) {
				return;
			}
			List<Node> nodes = new ArrayList<>();
			previews.put(key, nodes);
			LibraryCatalog.Entry e = row.entry;
			Display display = shell.getDisplay();
			Thread t = new Thread(() -> {
				BooleanSupplier cancelled = () -> display.isDisposed() || shell.isDisposed();
				try {
					host.preview(e.groupId(), e.artifactId(), v, deps, natives, skip, node -> {
						if (!display.isDisposed()) {
							display.asyncExec(() -> {
								if (!shell.isDisposed()) {
									nodes.add(node);
									if (key.equals(previewKey)) {
										renderPreview(key);
									}
								}
							});
						}
					}, cancelled);
				} finally {
					if (!display.isDisposed()) {
						display.asyncExec(() -> {
							if (!shell.isDisposed()) {
								previewsDone.add(key);
								if (key.equals(previewKey)) {
									renderPreview(key);
								}
							}
						});
					}
				}
			}, "Preview of " + e.coordinates());
			t.setDaemon(true);
			t.start();
		});
	}

	/* The tree of a preview with the notes (cache, list, Bio7, conflicts) and the sum */
	private void renderPreview(String key) {
		List<Node> nodes = previews.get(key);
		if (nodes == null || tree.isDisposed()) {
			return;
		}
		boolean done = previewsDone.contains(key);
		String[] items = host.listItems();
		tree.setRedraw(false);
		tree.removeAll();
		List<TreeItem> parents = new ArrayList<>();
		int jars = 0, cached = 0, conflicts = 0, skipped = 0;
		long size = 0;
		boolean unknown = false;
		for (Node n : nodes) {
			while (parents.size() > n.depth()) {
				parents.remove(parents.size() - 1);
			}
			TreeItem item = parents.isEmpty() ? new TreeItem(tree, SWT.NONE) : new TreeItem(parents.get(parents.size() - 1), SWT.NONE);
			String note = note(n, items);
			item.setText(new String[] { n.artifactId() + (n.classifier() != null ? " (" + n.classifier() + ")" : ""), n.version(),
					n.pomOnly() || n.skipped() ? "" : n.size() < 0 ? "?" : size(n.size()), note });
			item.setData(n);
			if (note.startsWith("in the list as") || note.startsWith("Bio7 has")) {
				conflicts++;
			}
			while (parents.size() < n.depth() + 1) {
				parents.add(item);
			}
			parents.set(n.depth(), item);
			if (n.skipped()) {
				skipped++;
			} else if (!n.pomOnly()) {
				jars++;
				if (n.cached()) {
					cached++;
				} else if (n.size() < 0) {
					unknown = true;
				} else {
					size += n.size();
				}
			}
		}
		for (TreeItem item : tree.getItems()) {
			expand(item, 0);
		}
		tree.setRedraw(true);
		StringBuilder b = new StringBuilder();
		b.append(jars).append(jars == 1 ? " JAR" : " JARs");
		b.append(", ").append(size(size)).append(unknown ? "+" : "").append(" to download");
		if (cached > 0) {
			b.append(", ").append(cached).append(" in the cache");
		}
		if (skipped > 0) {
			b.append(", ").append(skipped).append(" skipped");
		}
		if (conflicts > 0) {
			b.append(", ").append(conflicts).append(conflicts == 1 ? " other version" : " other versions");
		}
		if (!done) {
			b.append("  (resolving...)");
		}
		treeSummary.setText(b.toString());
		treeSummary.setToolTipText("Other versions: the list or Bio7 has another version of a dependency. A download replaces versions in the list only for the library itself (Update).");
	}

	/* The first two levels open */
	private static void expand(TreeItem item, int depth) {
		if (depth < 1 && item.getItemCount() > 0) {
			item.setExpanded(true);
			for (TreeItem c : item.getItems()) {
				expand(c, depth + 1);
			}
		}
	}

	private String note(Node n, String[] items) {
		if (n.skipped()) {
			return "included in Bio7, skipped";
		}
		if (n.pomOnly()) {
			return "POM only (no JAR)";
		}
		List<String> notes = new ArrayList<>();
		if (n.classifier() == null) {
			String listed = listedVersion(n.groupId(), n.artifactId(), items);
			if (listed != null) {
				notes.add(listed.equals(n.version()) ? "in the list" : "in the list as " + listed);
			}
			String inBio7 = LibraryCatalog.bundledVersion(entry(n.groupId(), n.artifactId()), bundled);
			if (inBio7 != null) {
				notes.add(inBio7.equals(n.version()) || inBio7.isEmpty() ? "also in Bio7" : "Bio7 has " + inBio7);
			}
		}
		if (n.cached()) {
			notes.add("in the cache");
		} else if (n.size() < 0) {
			notes.add("not found");
		}
		return String.join(", ", notes);
	}

	private static String listedVersion(String groupId, String artifactId, String[] items) {
		String pattern = "/" + groupId.replace('.', '/') + "/" + artifactId + "/";
		for (String item : items) {
			String n = item.replace('\\', '/');
			int i = repositoryPath(n, pattern);
			if (i >= 0) {
				String rest = n.substring(i + pattern.length());
				int slash = rest.indexOf('/');
				if (slash > 0) {
					return rest.substring(0, slash);
				}
			}
		}
		return null;
	}

	private static String size(long bytes) {
		if (bytes < 1024 * 1024) {
			return Math.max(1, Math.round(bytes / 1024.0)) + " KB";
		}
		return String.format(Locale.ROOT, bytes < 100L * 1024 * 1024 ? "%.1f MB" : "%.0f MB", bytes / (1024.0 * 1024.0));
	}

	/* ---------------------------------------------------------------- remove */

	/*
	 * Removes a library, with the dependencies that came with it (the record of
	 * the download, else the resolved dependencies) which no other library in
	 * the list needs.
	 */
	@Override
	public void remove(LibraryList.Row row) {
		if (busy) {
			return;
		}
		String coordinates = row.entry.coordinates() + ":" + row.listed;
		Map<String, List<String>> records = host.records();
		List<String> recorded = records.get(coordinates);
		if (recorded != null) {
			askRemove(row, dependencyPaths(row, recorded, records), true);
			return;
		}
		/* Added before the records, or with a pasted text: the dependencies of the POM */
		setBusy(true, "Finding the dependencies of " + row.entry.name() + " " + row.listed + "...");
		List<Node> nodes = new ArrayList<>();
		Display display = shell.getDisplay();
		Thread t = new Thread(() -> {
			try {
				host.preview(row.entry.groupId(), row.entry.artifactId(), row.listed, true, false, null, nodes::add, () -> display.isDisposed());
			} finally {
				if (!display.isDisposed()) {
					display.asyncExec(() -> {
						if (shell.isDisposed()) {
							return;
						}
						setBusy(false, "");
						List<String> paths = new ArrayList<>();
						for (String item : host.listItems()) {
							String n = item.replace('\\', '/');
							for (Node node : nodes) {
								if (node.depth() > 0 && repositoryPath(n, "/" + node.groupId().replace('.', '/') + "/" + node.artifactId() + "/" + node.version() + "/") >= 0) {
									paths.add(item);
									break;
								}
							}
						}
						askRemove(row, dependencyPaths(row, paths, host.records()), false);
					});
				}
			}
		}, "Dependencies of " + coordinates);
		t.setDaemon(true);
		t.start();
	}

	/*
	 * The paths of candidates in the list without the library itself and
	 * without the JARs of other libraries in the list (their records)
	 */
	private List<String> dependencyPaths(LibraryList.Row row, List<String> candidates, Map<String, List<String>> records) {
		String[] items = host.listItems();
		Set<String> inList = new HashSet<>();
		for (String item : items) {
			inList.add(item.replace('\\', '/'));
		}
		Set<String> needed = new HashSet<>();
		String own = row.entry.coordinates() + ":" + row.listed;
		for (Map.Entry<String, List<String>> r : records.entrySet()) {
			if (r.getKey().equals(own)) {
				continue;
			}
			String[] gav = r.getKey().split(":");
			if (gav.length != 3 || listedVersion(gav[0], gav[1], items) == null || !gav[2].equals(listedVersion(gav[0], gav[1], items))) {
				continue; // that library is not in the list (any more)
			}
			for (String p : r.getValue()) {
				needed.add(p.replace('\\', '/'));
			}
		}
		List<String> result = new ArrayList<>();
		for (String c : candidates) {
			String n = c.replace('\\', '/');
			if (inList.contains(n) && !needed.contains(n) && !row.paths.contains(c) && !row.paths.contains(n) && !result.contains(c)) {
				result.add(c);
			}
		}
		return result;
	}

	private void askRemove(LibraryList.Row row, List<String> dependencies, boolean recorded) {
		String files = String.join("\n", row.paths);
		if (dependencies.isEmpty()) {
			if (confirm("Remove " + row.entry.name(), "Remove " + row.entry.name() + " " + row.listed + " from the list of libraries?\n\n" + files
					+ "\n\nThe downloaded files stay in the libraries folder.")) {
				host.remove(new ArrayList<>(row.paths));
				message(row.entry.name() + " removed from the list. Press OK or Apply in the preferences to keep it.");
				fillList();
			}
			return;
		}
		StringBuilder names = new StringBuilder();
		int shown = 0;
		for (String d : dependencies) {
			if (shown++ == 12) {
				names.append("... and ").append(dependencies.size() - 12).append(" more\n");
				break;
			}
			String n = d.replace('\\', '/');
			names.append(n.substring(n.lastIndexOf('/') + 1)).append('\n');
		}
		MessageBox box = new MessageBox(shell, SWT.ICON_QUESTION | SWT.YES | SWT.NO | SWT.CANCEL);
		box.setText("Remove " + row.entry.name());
		box.setMessage("Remove " + row.entry.name() + " " + row.listed + " from the list of libraries?\n\n" + dependencies.size()
				+ (dependencies.size() == 1 ? " dependency" : " dependencies") + " came with it"
				+ (recorded ? "" : " (from its POM)") + " and no other library in the list needs them:\n\n" + names
				+ "\nYes: remove the library with these dependencies.\nNo: remove only the library.\n\n"
				+ (recorded ? "" : "Libraries added before this version of Bio7 have no record of their dependencies: check that they don't need these JARs.\n")
				+ "The downloaded files stay in the libraries folder.");
		int answer = box.open();
		if (answer == SWT.CANCEL) {
			return;
		}
		List<String> paths = new ArrayList<>(row.paths);
		if (answer == SWT.YES) {
			paths.addAll(dependencies);
		}
		host.remove(paths);
		message(row.entry.name() + (answer == SWT.YES ? " and " + dependencies.size() + (dependencies.size() == 1 ? " dependency" : " dependencies") : "")
				+ " removed from the list. Press OK or Apply in the preferences to keep it.");
		fillList();
	}

	private boolean confirm(String title, String text) {
		MessageBox box = new MessageBox(shell, SWT.ICON_QUESTION | SWT.OK | SWT.CANCEL);
		box.setText(title);
		box.setMessage(text);
		return box.open() == SWT.OK;
	}

	/* The further catalogs: one address (https://...) or file per line */
	private void editSources() {
		Shell s = new Shell(shell, SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
		s.setText("Library Catalogs");
		s.setLayout(new GridLayout(1, false));
		Label info = new Label(s, SWT.WRAP);
		info.setText("The default catalog:\n" + LibraryCatalog.DEFAULT_URL
				+ "\n\nFurther catalogs (one address or file per line, e.g. the catalog of a lab or a course; a JSON file like the default catalog). A library of a further catalog replaces the same library of the default catalog.");
		GridData id = new GridData(SWT.FILL, SWT.CENTER, true, false);
		id.widthHint = 560;
		info.setLayoutData(id);
		Text text = new Text(s, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
		GridData td = new GridData(SWT.FILL, SWT.FILL, true, true);
		td.heightHint = 140;
		text.setLayoutData(td);
		text.setText(String.join("\n", sources()));
		Composite buttons = new Composite(s, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
		buttons.setLayout(new GridLayout(2, true));
		Button ok = new Button(buttons, SWT.PUSH);
		ok.setText("OK");
		ok.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button cancel = new Button(buttons, SWT.PUSH);
		cancel.setText("Cancel");
		cancel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		boolean[] changed = { false };
		ok.addListener(SWT.Selection, e -> {
			if (store() != null) {
				store().setValue(LibraryCatalog.SOURCES_PREF, text.getText().strip());
			}
			changed[0] = true;
			s.close();
		});
		cancel.addListener(SWT.Selection, e -> s.close());
		s.setDefaultButton(ok);
		s.pack();
		Rectangle p = shell.getBounds();
		s.setLocation(p.x + (p.width - s.getSize().x) / 2, p.y + (p.height - s.getSize().y) / 3);
		s.open();
		while (!s.isDisposed()) {
			if (!s.getDisplay().readAndDispatch()) {
				s.getDisplay().sleep();
			}
		}
		if (changed[0]) {
			refresh();
		}
	}
}
