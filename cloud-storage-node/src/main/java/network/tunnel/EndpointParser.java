package network.tunnel;

public final class EndpointParser {

    public record HostPort(String host, int port) {}

    private EndpointParser() {
    }

    public static HostPort parse(String endpoint, int defaultPort) {
        if (endpoint == null || endpoint.isBlank()) {
            return null;
        }
        String clean = endpoint.trim()
                .replaceFirst("^https?://", "")
                .replaceFirst("^tcp://", "");

        if (clean.contains(":")) {
            String[] parts = clean.split(":");
            if (parts.length != 2 || parts[0].isBlank()) {
                return null;
            }
            try {
                String host = parts[0].trim();
                int port = Integer.parseInt(parts[1].trim());
                if (port <= 0 || port > 65535) return null;
                return new HostPort(host, port);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return new HostPort(clean, defaultPort);
    }
}
