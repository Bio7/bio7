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
package com.eco.bio7.snippets;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The recipes of the snippets views (R, Python) and of their reference cards:
 * the recipes of Bio7 (r_recipes.tsv, python_recipes.tsv in this package) and
 * the own recipes of the user (~/.bio7/snippets/&lt;language&gt;_recipes.tsv).
 * A line: category TAB command TAB description; lines with # are comments; a ⏎
 * in a command is a line break (e.g., the lines of a loop with their indentation).
 */
public final class RecipeBook {

	/** A recipe: its category, the code and what it does (own: of the user). */
	public record Recipe(String category, String command, String description, boolean own) {
	}

	private RecipeBook() {
	}

	/** The recipes of a language ("r", "python"): of Bio7, then the own ones. */
	public static List<Recipe> load(String language) {
		List<Recipe> recipes = new ArrayList<>();
		try (InputStream in = RecipeBook.class.getResourceAsStream(language + "_recipes.tsv")) {
			if (in != null) {
				read(new InputStreamReader(in, StandardCharsets.UTF_8), false, recipes);
			}
		} catch (IOException e) {
			/* No recipes of Bio7 */
		}
		File own = userFile(language);
		if (own.isFile()) {
			try (Reader r = Files.newBufferedReader(own.toPath(), StandardCharsets.UTF_8)) {
				read(r, true, recipes);
			} catch (IOException e) {
				/* No own recipes */
			}
		}
		return recipes;
	}

	/** The file of the own recipes of a language. */
	public static File userFile(String language) {
		return new File(System.getProperty("user.home"), ".bio7" + File.separator + "snippets" + File.separator + language + "_recipes.tsv");
	}

	/** The categories in the order of their first recipe. */
	public static List<String> categories(List<Recipe> recipes) {
		Set<String> names = new LinkedHashSet<>();
		for (Recipe r : recipes) {
			names.add(r.category());
		}
		return new ArrayList<>(names);
	}

	/** The commands of a category (e.g., for the completion of the R-Shell). */
	public static String[] commands(List<Recipe> recipes, String category) {
		return recipes.stream().filter(r -> r.category().equals(category)).map(Recipe::command).toArray(String[]::new);
	}

	/** The descriptions of a category (in the order of the commands). */
	public static String[] descriptions(List<Recipe> recipes, String category) {
		return recipes.stream().filter(r -> r.category().equals(category)).map(Recipe::description).toArray(String[]::new);
	}

	private static void read(Reader reader, boolean own, List<Recipe> out) throws IOException {
		BufferedReader in = new BufferedReader(reader);
		String line;
		while ((line = in.readLine()) != null) {
			Recipe r = parse(line, own);
			if (r != null) {
				out.add(r);
			}
		}
	}

	/* A line as a recipe (null: a comment, an empty or an invalid line) */
	private static Recipe parse(String line, boolean own) {
		if (line.isBlank() || line.startsWith("#")) {
			return null;
		}
		String[] parts = line.split("\t", 3);
		if (parts.length < 2 || parts[0].isBlank() || parts[1].isBlank()) {
			return null;
		}
		/* ⏎ in a command: a line break (e.g., the lines of a loop) */
		return new Recipe(parts[0].strip(), parts[1].strip().replace("\u23CE", "\n"), parts.length > 2 ? parts[2].strip() : "", own);
	}

	/* ---------------- Changing the own recipes ---------------- */

	/** The first lines of a new file of own recipes. */
	static String header(String languageName) {
		return "# Own " + languageName + " recipes of the snippets view (New Recipes, Edit Recipe, Delete Recipes in the view).\n"
				+ "# A line: category <TAB> command <TAB> description. Lines with # are comments.\n";
	}

	/**
	 * A recipe as a line of the file: tabs and line breaks of the category and the
	 * description become spaces, the line breaks of the command ⏎ and its tabs four
	 * spaces.
	 */
	static String line(Recipe r) {
		String command = r.command().replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ").replace("\n", "\u23CE");
		return clean(r.category()) + "\t" + command.strip() + "\t" + clean(r.description());
	}

	private static String clean(String s) {
		return s == null ? "" : s.replaceAll("[\\t\\r\\n]+", " ").strip();
	}

	/** A recipe as it is read again after saving it as an own recipe (e.g., to select it after the reload). */
	public static Recipe normalized(Recipe r) {
		return parse(line(r), true);
	}

	/** Adds recipes at the end of the own recipes of a language (the file is created if necessary). */
	public static void addOwn(String language, String languageName, List<Recipe> added) throws IOException {
		List<String> lines = readLines(userFile(language), languageName);
		for (Recipe r : added) {
			lines.add(line(r));
		}
		writeLines(userFile(language), lines);
	}

	/**
	 * Replaces an own recipe in its line (the first one with its content).
	 *
	 * @return false if the recipe is not in the file (e.g., the file was changed)
	 */
	public static boolean replaceOwn(String language, String languageName, Recipe old, Recipe now) throws IOException {
		List<String> lines = readLines(userFile(language), languageName);
		int i = indexOf(lines, old);
		if (i < 0) {
			return false;
		}
		lines.set(i, line(now));
		writeLines(userFile(language), lines);
		return true;
	}

	/**
	 * Deletes own recipes (for each the first line with its content).
	 *
	 * @return the number of deleted recipes
	 */
	public static int deleteOwn(String language, String languageName, List<Recipe> deleted) throws IOException {
		List<String> lines = readLines(userFile(language), languageName);
		int n = 0;
		for (Recipe r : deleted) {
			int i = indexOf(lines, r);
			if (i >= 0) {
				lines.remove(i);
				n++;
			}
		}
		if (n > 0) {
			writeLines(userFile(language), lines);
		}
		return n;
	}

	/* The index of the first line with the recipe (-1: none) */
	private static int indexOf(List<String> lines, Recipe r) {
		Recipe wanted = new Recipe(r.category(), r.command(), r.description(), true);
		for (int i = 0; i < lines.size(); i++) {
			if (wanted.equals(parse(lines.get(i), true))) {
				return i;
			}
		}
		return -1;
	}

	/* The lines of the file (comments and the order are kept) or the header of a new file */
	private static List<String> readLines(File file, String languageName) throws IOException {
		if (file.isFile()) {
			return new ArrayList<>(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
		}
		return new ArrayList<>(List.of(header(languageName).split("\n")));
	}

	/* Written to a temporary file which then replaces the file (no half written file) */
	private static void writeLines(File file, List<String> lines) throws IOException {
		file.getParentFile().mkdirs();
		Path target = file.toPath();
		Path temp = Files.createTempFile(target.getParent(), file.getName(), ".tmp");
		try {
			Files.writeString(temp, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
			try {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temp);
		}
	}
}
