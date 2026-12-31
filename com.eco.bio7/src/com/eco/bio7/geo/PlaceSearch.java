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
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The search for places by their name with Photon (komoot, the data of
 * OpenStreetMap, © OpenStreetMap contributors, ODbL), the geocoder of the
 * WorldWind view too. Only on demand (one request for a search), as the fair
 * use of the public service asks.
 */
final class PlaceSearch {

	/** The address of the service. */
	static final String SERVICE = "https://photon.komoot.io/api/";

	/** The attribution of the results. */
	static final String ATTRIBUTION = "Places: Photon by komoot, © OpenStreetMap contributors";

	/** A place: its label and the area to show (west, south, east, north in longitude/latitude). */
	record Place(String label, double[] lonLat) {
	}

	private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();

	private PlaceSearch() {
	}

	/**
	 * Searches the places of a name (not in the UI thread); near: longitude and
	 * latitude to prefer the places near it (null: none).
	 */
	static List<Place> search(String query, double[] near) throws IOException, InterruptedException {
		StringBuilder url = new StringBuilder(SERVICE).append("?limit=12&q=").append(URLEncoder.encode(query.strip(), StandardCharsets.UTF_8));
		String lang = Locale.getDefault().getLanguage();
		if (List.of("de", "en", "fr").contains(lang)) {
			url.append("&lang=").append(lang);
		}
		if (near != null) {
			url.append(String.format(Locale.ROOT, "&lon=%.5f&lat=%.5f", near[0], near[1]));
		}
		HttpResponse<String> r = CLIENT.send(
				HttpRequest.newBuilder(URI.create(url.toString())).timeout(Duration.ofSeconds(30)).header("User-Agent", "Bio7 (place search of the map preview)").build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (r.statusCode() != 200) {
			throw new IOException("HTTP " + r.statusCode());
		}
		return parse(r.body());
	}

	/* The places of the GeoJSON answer */
	static List<Place> parse(String json) throws IOException {
		List<Place> places = new ArrayList<>();
		java.util.Set<String> labels = new java.util.HashSet<>();
		for (JsonNode f : new ObjectMapper().readTree(json).path("features")) {
			JsonNode c = f.path("geometry").path("coordinates"), p = f.path("properties");
			if (c.size() < 2) {
				continue;
			}
			double lon = c.get(0).asDouble(), lat = c.get(1).asDouble();
			double[] area;
			JsonNode e = p.path("extent");
			if (e.size() == 4) {
				/* minLon, maxLat, maxLon, minLat */
				double w = e.get(0).asDouble(), n = e.get(1).asDouble(), ea = e.get(2).asDouble(), s = e.get(3).asDouble();
				area = new double[] { Math.min(w, ea), Math.min(s, n), Math.max(w, ea), Math.max(s, n) };
			} else {
				double d = halfSize(p.path("osm_value").asText(""), p.path("type").asText(""));
				double dl = d / Math.max(0.1, Math.cos(Math.toRadians(lat)));
				area = new double[] { lon - dl, lat - d, lon + dl, lat + d };
			}
			String label = label(p);
			if (labels.add(label)) {
				places.add(new Place(label, area));
			}
		}
		return places;
	}

	/* Half the height (degrees) of the area of a place without an extent */
	private static double halfSize(String value, String type) {
		return switch (value.isEmpty() ? type : value) {
		case "city", "county", "state" -> 0.08;
		case "town", "district" -> 0.04;
		case "village", "suburb", "borough" -> 0.02;
		case "hamlet", "neighbourhood", "locality", "street" -> 0.008;
		default -> 0.004;
		};
	}

	/* "Name, street house, city, state, country (kind)" without repetitions */
	private static String label(JsonNode p) {
		LinkedHashSet<String> parts = new LinkedHashSet<>();
		String street = p.path("street").asText("");
		String house = p.path("housenumber").asText("");
		for (String s : new String[] { p.path("name").asText(""), street.isEmpty() ? "" : (street + (house.isEmpty() ? "" : " " + house)), p.path("city").asText(""),
				p.path("state").asText(""), p.path("country").asText("") }) {
			if (!s.isBlank()) {
				parts.add(s.strip());
			}
		}
		String kind = p.path("osm_value").asText("").replace('_', ' ');
		return String.join(", ", parts) + (kind.isEmpty() || kind.equals("yes") ? "" : " (" + kind + ")");
	}
}
