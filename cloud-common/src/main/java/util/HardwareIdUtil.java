package util;


import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;

public class HardwareIdUtil {

    public static String getHardwareId() {
        try {
            StringBuilder rawId = new StringBuilder();
            rawId.append(System.getProperty("os.name")).append("-");
            rawId.append(System.getProperty("user.name")).append("-");
            rawId.append(InetAddress.getLocalHost().getHostName()).append("-");

            // Lấy địa chỉ MAC của card mạng vật lý đầu tiên
            Enumeration<NetworkInterface> networks = NetworkInterface.getNetworkInterfaces();
            while (networks.hasMoreElements()) {
                NetworkInterface network = networks.nextElement();
                byte[] mac = network.getHardwareAddress();
                if (mac != null && !network.isLoopback()) {
                    for (byte b : mac) {
                        rawId.append(String.format("%02X", b));
                    }
                    break;
                }
            }

            // Băm SHA-256 để tạo chuỗi Hardware ID cố định, gọn gàng
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawId.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                hexString.append(String.format("%02x", b));
            }
            return hexString.toString();

        } catch (Exception e) {
            return "FALLBACK-" + System.getProperty("user.name").hashCode();
        }
    }
}
