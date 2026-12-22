import java.io.File;

public class AdminElevator {

    public static boolean isAdmin() {
        try {
            Process p = new ProcessBuilder("net", "session")
                    .redirectErrorStream(true)
                    .start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean relaunchAsAdminIfNeeded(String[] args) {
        if (!System.getProperty("os.name").toLowerCase().contains("win") || isAdmin()) {
            return false;
        }

        try {
            File currentJar = new File(AdminElevator.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());

            if (!currentJar.getName().endsWith(".jar")) {
                System.err.println("[System] Đang chạy từ IDE chưa có quyền Admin, bỏ qua tự động mở Firewall.");
                return false;
            }

            String javaBin = System.getProperty("java.home") + File.separator + "bin" + File.separator + "javaw.exe";
            String appArgs = String.join(" ", args);
            String jarArgs = String.format("-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -jar \"%s\" %s",
                    currentJar.getAbsolutePath(), appArgs).trim();

            ProcessBuilder pb = new ProcessBuilder(
                    "powershell.exe",
                    "-Command",
                    String.format("Start-Process -FilePath '%s' -ArgumentList '%s' -Verb RunAs", javaBin, jarArgs)
            );
            pb.start();
            return true;
        } catch (Exception e) {
            System.err.println("[System] Không thể tự động xin quyền Admin: " + e.getMessage());
            return false;
        }
    }
}
