package de.pitpath.sitevisit.services;

import de.pitpath.sitevisit.exceptions.types.BadRequestException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Identifies floor plan uploads by their bytes, never by the client's content type.
 * Accepts SVG, PNG and JPEG. SVGs must be plain drawings: no DOCTYPE, scripts or event handlers.
 */
public final class FloorPlanFiles {

    public static final long MAX_BYTES = 15L * 1024 * 1024;
    public static final int MAX_RASTER_SIDE = 8192;
    public static final String SVG = "image/svg+xml";
    public static final String PNG = "image/png";
    public static final String JPEG = "image/jpeg";
    private static final Pattern LENGTH = Pattern.compile("\\s*([0-9]*\\.?[0-9]+)\\s*(px)?\\s*");

    private FloorPlanFiles() {}

    public record Inspected(String contentType, Integer width, Integer height) {}

    public static Inspected inspect(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new BadRequestException("The floor plan file is empty");
        if (bytes.length > MAX_BYTES) throw new BadRequestException("Choose a floor plan under 15 MB");
        if (startsWith(bytes, 0x89, 'P', 'N', 'G')) return raster(bytes, PNG);
        if (startsWith(bytes, 0xFF, 0xD8, 0xFF)) return raster(bytes, JPEG);
        if (looksLikeXml(bytes)) return svg(bytes);
        throw new BadRequestException("Upload the floor plan as SVG, PNG or JPEG");
    }

    public static String extension(String contentType) {
        return switch (contentType) {
            case SVG -> "svg";
            case PNG -> "png";
            default -> "jpg";
        };
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) return false;
        }
        return true;
    }

    private static boolean looksLikeXml(byte[] bytes) {
        int i = startsWith(bytes, 0xEF, 0xBB, 0xBF) ? 3 : 0;
        while (i < bytes.length && Character.isWhitespace(bytes[i])) i++;
        return i < bytes.length && bytes[i] == '<';
    }

    private static Inspected raster(byte[] bytes, String type) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (input == null || !readers.hasNext()) throw unreadable();
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width > MAX_RASTER_SIDE || height > MAX_RASTER_SIDE) {
                    throw new BadRequestException("Floor plan images can be up to 8192 pixels per side");
                }
                return new Inspected(type, width, height);
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw unreadable();
        }
    }

    private static BadRequestException unreadable() {
        return new BadRequestException("Could not read the floor plan. Upload an SVG, PNG or JPEG");
    }

    private static Inspected svg(byte[] bytes) {
        Element root;
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            root = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        } catch (Exception e) {
            throw new BadRequestException("Could not read the SVG. Export it again as plain SVG without a DOCTYPE");
        }
        if (!"svg".equals(localName(root))) throw new BadRequestException("Upload the floor plan as SVG, PNG or JPEG");
        rejectActiveContent(root);
        Double width = length(root.getAttribute("width"));
        Double height = length(root.getAttribute("height"));
        String[] box = root.getAttribute("viewBox").trim().split("[\\s,]+");
        if ((width == null || height == null) && box.length == 4) {
            try {
                width = width == null ? Double.parseDouble(box[2]) : width;
                height = height == null ? Double.parseDouble(box[3]) : height;
            } catch (NumberFormatException ignored) {
                // Leave the size unknown. The drawing still renders at its default size.
            }
        }
        return new Inspected(SVG, positive(width), positive(height));
    }

    private static void rejectActiveContent(Element element) {
        if ("script".equalsIgnoreCase(localName(element))) {
            throw new BadRequestException("Remove scripts from the SVG before uploading it");
        }
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String name = localName(attribute).toLowerCase(Locale.ROOT);
            if (name.startsWith("on")) throw new BadRequestException("Remove scripts from the SVG before uploading it");
            String value = attribute.getNodeValue().trim().toLowerCase(Locale.ROOT);
            if (name.equals("href") && value.startsWith("javascript:")) {
                throw new BadRequestException("Remove scripts from the SVG before uploading it");
            }
        }
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) rejectActiveContent(child);
        }
    }

    private static String localName(Node node) {
        return node.getLocalName() != null ? node.getLocalName() : node.getNodeName();
    }

    private static Double length(String value) {
        if (value == null || value.isBlank()) return null;
        Matcher matcher = LENGTH.matcher(value);
        return matcher.matches() ? Double.parseDouble(matcher.group(1)) : null;
    }

    private static Integer positive(Double value) {
        return value == null || value <= 0 || value > 1_000_000 ? null : (int) Math.round(value);
    }
}
