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

import java.util.List;

import com.eco.bio7.snippets.RecipeBook.Recipe;
import com.eco.bio7.util.HtmlTheme;

/**
 * The reference card of recipes: an HTML page with a table (command,
 * description) per category, a table of contents and a search field, in the
 * colors of the theme (the CSS of the theme for the local pages) and with a
 * print layout (two columns, a category not split over pages if possible).
 */
public final class ReferenceCard {

	private ReferenceCard() {
	}

	/** The HTML of the reference card of the recipes. */
	public static String html(String title, List<Recipe> recipes) {
		StringBuilder b = new StringBuilder();
		b.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>").append(esc(title)).append("</title><style>");
		b.append("""
				body { font-family: -apple-system, 'Segoe UI', Helvetica, Arial, sans-serif; margin: 16px 20px; font-size: 13px; }
				h1 { font-size: 20px; margin: 0 0 4px 0; }
				.intro { opacity: 0.7; margin-bottom: 10px; }
				nav { margin: 8px 0 14px 0; line-height: 1.8; }
				nav a { margin-right: 12px; text-decoration: none; white-space: nowrap; }
				#filter { width: 100%; max-width: 420px; padding: 4px 6px; margin-bottom: 8px; font-size: 13px; }
				.cards { column-width: 520px; column-gap: 28px; }
				section { break-inside: avoid-column; page-break-inside: avoid; margin: 0 0 18px 0; display: inline-block; width: 100%; }
				h2 { font-size: 15px; margin: 0 0 4px 0; padding-bottom: 2px; border-bottom: 2px solid currentColor; }
				table { border-collapse: collapse; width: 100%; }
				td { vertical-align: top; padding: 3px 6px 3px 0; border-bottom: 1px solid rgba(128,128,128,0.25); }
				td.cmd { font-family: Menlo, Consolas, 'DejaVu Sans Mono', monospace; font-size: 12px; white-space: pre-wrap; word-break: break-word; width: 56%; }
				td.own { font-style: italic; }
				tr.hidden, section.hidden { display: none; }
				@media print {
				  body { margin: 0; font-size: 10px; }
				  nav, #filter, .intro { display: none; }
				  .cards { column-count: 2; column-width: auto; column-gap: 16px; }
				  section { display: block; break-inside: auto; page-break-inside: auto; margin-bottom: 10px; }
				  h2 { break-after: avoid; page-break-after: avoid; }
				  tr { break-inside: avoid; page-break-inside: avoid; }
				  td.cmd { font-size: 9px; }
				  h2 { font-size: 12px; }
				}
				""");
		/* The colors of the theme (dark or custom theme) */
		String themeCss;
		try {
			themeCss = HtmlTheme.getCss();
		} catch (RuntimeException e) {
			themeCss = null;
		}
		if (themeCss != null) {
			b.append(themeCss);
		}
		b.append("</style></head><body>");
		b.append("<h1>").append(esc(title)).append("</h1>");
		b.append("<div class=\"intro\">").append(recipes.size()).append(" recipes of the snippets view of Bio7. Print or save as PDF with the print function of the browser.</div>");
		List<String> categories = RecipeBook.categories(recipes);
		b.append("<nav>");
		for (String c : categories) {
			b.append("<a href=\"#").append(id(c)).append("\">").append(esc(c)).append("</a>");
		}
		b.append("</nav>");
		b.append("<input id=\"filter\" type=\"search\" placeholder=\"Filter (command or description)\" oninput=\"filterRecipes(this.value)\">");
		b.append("<div class=\"cards\">");
		for (String c : categories) {
			b.append("<section id=\"").append(id(c)).append("\"><h2>").append(esc(c)).append("</h2><table>");
			for (Recipe r : recipes) {
				if (r.category().equals(c)) {
					b.append("<tr><td class=\"cmd").append(r.own() ? " own" : "").append("\">").append(esc(r.command())).append("</td><td>")
							.append(esc(r.description())).append("</td></tr>");
				}
			}
			b.append("</table></section>");
		}
		b.append("</div>");
		b.append("""
				<script>
				function filterRecipes(text) {
				  var t = text.toLowerCase();
				  document.querySelectorAll('section').forEach(function (s) {
				    var shown = 0;
				    s.querySelectorAll('tr').forEach(function (r) {
				      var hit = !t || r.textContent.toLowerCase().indexOf(t) >= 0;
				      r.classList.toggle('hidden', !hit);
				      if (hit) shown++;
				    });
				    s.classList.toggle('hidden', shown === 0);
				  });
				}
				</script>
				""");
		b.append("</body></html>");
		return b.toString();
	}

	private static String id(String category) {
		return category.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
	}

	private static String esc(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}
}
