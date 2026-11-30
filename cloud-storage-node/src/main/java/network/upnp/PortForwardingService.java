package network.upnp;

import config.NodeConfig;
import org.bitlet.weupnp.GatewayDevice;
import org.bitlet.weupnp.GatewayDiscover;
import org.bitlet.weupnp.PortMappingEntry;
import util.NetworkIpUtils;

import java.util.Map;

public class PortForwardingService implements AutoCloseable {

    private final NodeConfig config;
    private GatewayDevice activeGateway;
    private String externalIpAddress;
    private boolean tcpMapped = false;
    private boolean webMapped = false;

    public PortForwardingService(NodeConfig config) {
        this.config = config;
    }

    public void start() {
        if (!config.isEnableUpnp()) {
            System.out.println("[UPnP] Tính năng tự động mở Port Internet đang tắt trong node.properties.");
            return;
        }

        try {
            System.out.println("[UPnP] Đang tìm kiếm Router hỗ trợ UPnP trong mạng...");
            GatewayDiscover discover = new GatewayDiscover();
            Map<java.net.InetAddress, GatewayDevice> gateways = discover.discover();

            if (gateways.isEmpty()) {
                System.err.println("[UPnP] Không tìm thấy Router nào hỗ trợ UPnP.");
                return;
            }

            this.activeGateway = discover.getValidGateway();
            if (this.activeGateway == null) {
                System.err.println("[UPnP] Không tìm thấy Gateway hợp lệ.");
                return;
            }

            this.externalIpAddress = activeGateway.getExternalIPAddress();
            String localLanIp = NetworkIpUtils.getLocalLanIp();

            System.out.println("[UPnP] Đã kết nối Router: " + activeGateway.getFriendlyName());
            System.out.println("[UPnP] Địa chỉ IP Public (Internet): " + externalIpAddress);

            this.tcpMapped = mapPort(config.getTcpPort(), localLanIp, "TCP", "PrivateCloud-Binary-TCP");

            if (config.isMaster()) {
                this.webMapped = mapPort(config.getWebPort(), localLanIp, "TCP", "PrivateCloud-Web-UI");
            }

        } catch (Exception e) {
            System.err.println("[UPnP] Lỗi cấu hình Port Forwarding: " + e.getMessage());
        }
    }

    private boolean mapPort(int port, String localIp, String protocol, String description) {
        try {
            PortMappingEntry existing = new PortMappingEntry();
            if (activeGateway.getSpecificPortMappingEntry(port, protocol, existing)) {
                if (localIp.equals(existing.getInternalClient())) {
                    System.out.println("[UPnP] Cổng " + port + " (" + protocol + ") đã được mở sẵn cho máy này.");
                    return true;
                }
            }

            boolean success = activeGateway.addPortMapping(port, port, localIp, protocol, description);
            if (success) {
                System.out.printf("[UPnP] Mở cổng thành công: %s:%d -> %s:%d (%s)%n",
                        externalIpAddress, port, localIp, port, description);
            } else {
                System.err.println("[UPnP] Router từ chối mở cổng: " + port);
            }
            return success;
        } catch (Exception e) {
            System.err.println("[UPnP] Lỗi khi mở cổng " + port + ": " + e.getMessage());
            return false;
        }
    }

    public String getExternalIpAddress() { return externalIpAddress; }
    public boolean isTcpMapped() { return tcpMapped; }
    public boolean isWebMapped() { return webMapped; }

    @Override
    public void close() {
        if (activeGateway == null) return;
        try {
            if (tcpMapped) {
                activeGateway.deletePortMapping(config.getTcpPort(), "TCP");
            }
            if (webMapped) {
                activeGateway.deletePortMapping(config.getWebPort(), "TCP");
            }
        } catch (Exception ignored) {
        }
    }
}
