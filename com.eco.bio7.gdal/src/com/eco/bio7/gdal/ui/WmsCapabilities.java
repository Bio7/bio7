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
package com.eco.bio7.gdal.ui;

import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Reads the layers of a WMS (GetCapabilities) and builds the address of a layer
 * for the web maps of the preferences.
 */
final class WmsCapabilities {

	/** A layer of a WMS: its name, title, attribution and coordinate systems (also of its parents). */
	record Layer(String name, String title, String attribution, Set<String> crs) {
		/** If WorldWind can show it (longitude/latitude). */
		boolean lonLat() {
			return crs.contains("EPSG:4326");
		}

		/** If it is offered in Web Mercator (like the other web maps). */
		boolean webMercator() {
			return crs.contains("EPSG:3857") || crs.contains("EPSG:900913") || crs.contains("EPSG:102100");
		}
	}

	/** The layers and the title of a service. */
	record Service(String title, String version, List<Layer> layers) {
	}

	private WmsCapabilities() {
	}

	/* The address without the parameters of the requests of a WMS (other parameters, e.g., a key, are kept) */
	static String base(String address) {
		String a = address.strip().replaceFirst("(?i)^WMS:", "");
		int q = a.indexOf('?');
		if (q < 0) {
			return a;
		}
		StringBuilder keep = new StringBuilder();
		for (String part : a.substring(q + 1).split("&")) {
			String k = (part.contains("=") ? part.substring(0, part.indexOf('=')) : part).toUpperCase(Locale.ROOT);
			if (part.isEmpty() || Set.of("SERVICE", "REQUEST", "VERSION", "LAYERS", "STYLES", "FORMAT", "CRS", "SRS", "BBOX", "WIDTH", "HEIGHT", "TRANSPARENT").contains(k)) {
				continue;
			}
			keep.append(keep.isEmpty() ? "" : "&").append(part);
		}
		return a.substring(0, q) + (keep.isEmpty() ? "" : "?" + keep);
	}

	/* A parameter of an address, null if missing */
	static String parameter(String address, String key) {
		int q = address.indexOf('?');
		if (q < 0) {
			return null;
		}
		for (String part : address.substring(q + 1).split("&")) {
			int e = part.indexOf('=');
			if (e > 0 && part.substring(0, e).equalsIgnoreCase(key)) {
				return URLDecoder.decode(part.substring(e + 1), StandardCharsets.UTF_8);
			}
		}
		return null;
	}

	/** Reads the capabilities of the WMS of an address (in a background thread: network). */
	static Service read(String address) throws Exception {
		String base = base(address);
		String url = base + (base.contains("?") ? "&" : "?") + "SERVICE=WMS&REQUEST=GetCapabilities";
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
		HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).header("User-Agent", "Bio7 web map preferences").GET().build();
		HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
		if (response.statusCode() / 100 != 2) {
			response.body().close();
			throw new java.io.IOException("the server answered with the status " + response.statusCode());
		}
		DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
		f.setNamespaceAware(true);
		/* No external entities or documents */
		f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
		f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", false);
		f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		f.setFeature("http://xml.org/sax/features/external-general-entities", false);
		f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
		f.setExpandEntityReferences(false);
		Document doc;
		try (InputStream in = response.body()) {
			doc = f.newDocumentBuilder().parse(in);
		}
		Element root = doc.getDocumentElement();
		String rootName = root.getLocalName() == null ? root.getNodeName() : root.getLocalName();
		if (!rootName.contains("Capabilities")) {
			throw new java.io.IOException("the answer is no capabilities document of a WMS (" + rootName + ")");
		}
		String version = root.getAttribute("version");
		Element service = child(root, "Service");
		String title = service == null ? "" : text(child(service, "Title"));
		List<Layer> layers = new ArrayList<>();
		Element capability = child(root, "Capability");
		if (capability != null) {
			for (Element l : children(capability, "Layer")) {
				collect(l, new LinkedHashSet<>(), "", layers);
			}
		}
		return new Service(title, version.isEmpty() ? "1.3.0" : version, layers);
	}

	/* The named layers of a layer and its children (the coordinate systems and the attribution are inherited) */
	private static void collect(Element layer, Set<String> parentCrs, String parentAttribution, List<Layer> out) {
		Set<String> crs = new LinkedHashSet<>(parentCrs);
		for (Element c : children(layer, "CRS")) {
			crs.add(text(c).toUpperCase(Locale.ROOT));
		}
		for (Element c : children(layer, "SRS")) {
			for (String s : text(c).split("\\s+")) {
				if (!s.isEmpty()) {
					crs.add(s.toUpperCase(Locale.ROOT));
				}
			}
		}
		Element at = child(layer, "Attribution");
		String attribution = at == null ? parentAttribution : text(child(at, "Title"));
		if (attribution.isEmpty()) {
			attribution = parentAttribution;
		}
		String name = text(child(layer, "Name"));
		if (!name.isEmpty()) {
			out.add(new Layer(name, text(child(layer, "Title")), attribution, crs));
		}
		for (Element l : children(layer, "Layer")) {
			collect(l, crs, attribution, out);
		}
	}

	/**
	 * The address of a layer of a WMS: Web Mercator if offered (as the other web
	 * maps), else longitude/latitude.
	 */
	static String address(String address, Service service, Layer layer) {
		String base = base(address);
		String version = service.version().startsWith("1.1") ? "1.1.1" : "1.3.0";
		String crs = layer.webMercator() ? "EPSG:3857" : "EPSG:4326";
		String format = parameter(address, "FORMAT");
		return base + (base.contains("?") ? "&" : "?") + "SERVICE=WMS&VERSION=" + version + "&LAYERS=" + encode(layer.name())
				+ (version.equals("1.3.0") ? "&CRS=" : "&SRS=") + crs + "&FORMAT=" + (format == null ? "image/png" : format);
	}

	private static String encode(String s) {
		return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8).replace("%2C", ",").replace("%3A", ":");
	}

	private static String text(Element e) {
		return e == null ? "" : e.getTextContent().strip();
	}

	private static Element child(Element parent, String name) {
		for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element e && name.equals(e.getLocalName() == null ? e.getNodeName() : e.getLocalName())) {
				return e;
			}
		}
		return null;
	}

	private static List<Element> children(Element parent, String name) {
		List<Element> list = new ArrayList<>();
		for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element e && name.equals(e.getLocalName() == null ? e.getNodeName() : e.getLocalName())) {
				list.add(e);
			}
		}
		return list;
	}
}
