package de.pitpath.sitevisit.config;

final class PropertyValues {

    private PropertyValues() {}

    // Spring's .properties importer retains quotes from shell-style .env files.
    static String unquote(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        if (trimmed.length() >= 2) {
            char delimiter = trimmed.charAt(0);
            if ((delimiter == '"' || delimiter == '\'') && trimmed.charAt(trimmed.length() - 1) == delimiter) {
                return trimmed.substring(1, trimmed.length() - 1);
            }
        }
        return trimmed;
    }
}
