package network.udp;


import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

public final class NetworkIpUtils {

    private NetworkIpUtils() {
    }

    /**
     * Lấy địa chỉ IPv4 nội bộ (LAN) thực tế của máy tính
     */
    public static String getLocalLanIp() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();

                // Bỏ qua card mạng đang tắt, loopback (127.0.0.1) hoặc card mạng ảo
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual() || isVirtualInterfaceName(iface.getDisplayName())) {
                    continue;
                }

                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return "127.0.0.1";
    }

    /**
     * Lấy danh sách tất cả địa chỉ Broadcast của các card mạng đang hoạt động (VD: 192.168.1.255)
     */
    public static List<InetAddress> getBroadcastAddresses() {
        List<InetAddress> broadcastList = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : iface.getInterfaceAddresses()) {
                    InetAddress broadcast = interfaceAddress.getBroadcast();
                    if (broadcast != null) {
                        broadcastList.add(broadcast);
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return broadcastList;
    }

    private static boolean isVirtualInterfaceName(String displayName) {
        if (displayName == null) return false;
        String lower = displayName.toLowerCase();
        return lower.contains("vmware") || lower.contains("virtualbox")
                || lower.contains("hyper-v") || lower.contains("docker")
                || lower.contains("wsl") || lower.contains("vethernet");
    }
}
