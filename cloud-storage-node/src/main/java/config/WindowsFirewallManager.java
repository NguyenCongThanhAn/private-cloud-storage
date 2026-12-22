package config;

import java.util.List;
import model.NodeInfo;

public class WindowsFirewallManager {

    private static final List<String> ALL_RULES = List.of(
            "PrivateCloud_TCP",
            "PrivateCloud_WEB",
            "PrivateCloud_UDP"
    );

    public static void openPortsForNode(NodeConfig config) {
        if (!isWindows()) return;

        // Xóa sạch rule cũ trước (phòng trường hợp lần trước tắt đột ngột hoặc đổi từ MASTER sang SLAVE)
        closeAllPorts();

        boolean isMaster = config.getRole() == NodeInfo.NodeRole.MASTER;

        if (isMaster) {
            // 3 cổng cho MASTER: TCP, Web (HTTP), UDP Discovery
            addRule("PrivateCloud_TCP", "TCP", config.getTcpPort());
            addRule("PrivateCloud_WEB", "TCP", config.getWebPort());
            addRule("PrivateCloud_UDP", "UDP", config.getUdpDiscoveryPort());
        } else {
            // 2 cổng cho SLAVE: TCP và UDP Discovery (điều chỉnh lại nếu Slave của bạn dùng 2 cổng khác)
            addRule("PrivateCloud_TCP", "TCP", config.getTcpPort());
            addRule("PrivateCloud_UDP", "UDP", config.getUdpDiscoveryPort());
        }
    }

    public static void closeAllPorts() {
        if (!isWindows()) return;
        for (String ruleName : ALL_RULES) {
            deleteRule(ruleName);
        }
    }

    private static void addRule(String ruleName, String protocol, int port) {
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "netsh", "advfirewall", "firewall", "add", "rule",
                    "name=" + ruleName,
                    "dir=in",
                    "action=allow",
                    "protocol=" + protocol,
                    "localport=" + port,
                    "profile=any"
            );
            int exitCode = pb.start().waitFor();
            if (exitCode == 0) {
                System.out.println("[Firewall] Đã mở cổng " + protocol + " " + port + " (" + ruleName + ")");
            } else {
                System.err.println("[Firewall] Không đủ quyền Admin để mở cổng " + port);
            }
        } catch (Exception e) {
            System.err.println("[Firewall] Lỗi mở cổng " + port + ": " + e.getMessage());
        }
    }

    private static void deleteRule(String ruleName) {
        try {
            new ProcessBuilder("netsh", "advfirewall", "firewall", "delete", "rule", "name=" + ruleName)
                    .start().waitFor();
        } catch (Exception ignored) {
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }
}
