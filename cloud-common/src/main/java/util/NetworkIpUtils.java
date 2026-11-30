package util;


import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;

public final class NetworkIpUtils {

    private record ScoredIp(String ip, int score) {}

    private NetworkIpUtils() {
    }

    /**
     * Lấy địa chỉ IPv4 nội bộ tốt nhất (Ưu tiên card vật lý, dự phòng card máy ảo)
     */
    public static String getLocalLanIp() {
        List<ScoredIp> candidates = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }

                int score = evaluateInterfaceScore(iface);
                Enumeration<InetAddress> addresses = iface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        candidates.add(new ScoredIp(addr.getHostAddress(), score));
                    }
                }
            }
        } catch (SocketException ignored) {
        }

        return candidates.stream()
                .max(Comparator.comparingInt(ScoredIp::score))
                .map(ScoredIp::ip)
                .orElse("127.0.0.1");
    }

    /**
     * Lấy toàn bộ địa chỉ Broadcast (cả mạng thật lẫn mạng ảo Host-Only) để UDP Discovery hoạt động mọi môi trường
     */
    public static List<InetAddress> getBroadcastAddresses() {
        List<InetAddress> broadcastList = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface iface = interfaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : iface.getInterfaceAddresses()) {
                    InetAddress broadcast = interfaceAddress.getBroadcast();
                    if (broadcast != null && !broadcastList.contains(broadcast)) {
                        broadcastList.add(broadcast);
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return broadcastList;
    }

    private static int evaluateInterfaceScore(NetworkInterface iface) {
        String name = (iface.getDisplayName() != null) ? iface.getDisplayName().toLowerCase() : "";
        if (iface.isVirtual() || name.contains("docker") || name.contains("wsl") || name.contains("vethernet")) {
            return 10; // Mạng container/WSL nội bộ
        }
        if (name.contains("vmware") || name.contains("virtualbox") || name.contains("hyper-v")) {
            return 30; // Mạng máy ảo (dùng khi test Host-Only)
        }
        return 100; // Card Wi-Fi / Ethernet vật lý ưu tiên cao nhất
    }
}
