package ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

public class TunnelDialog extends JDialog {

    private boolean confirmed = false;
    private String tunnelWebUrl = "";
    private String tunnelTcpEndpoint = "";

    public TunnelDialog(Frame owner, String targetName, String currentWebUrl, String currentTcpEndpoint) {
        super(owner, "Cấu hình Public Tunnel - " + targetName, true);
        setSize(490, 260);
        setLocationRelativeTo(owner);
        setResizable(false);

        Color navy = new Color(25, 45, 75);
        Color blue = new Color(45, 115, 220);

        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBackground(Color.WHITE);
        root.setBorder(new EmptyBorder(18, 20, 18, 20));

        JLabel titleLabel = new JLabel("Cấu hình Endpoint truy cập Internet (Ngrok / Cloudflare)");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 15));
        titleLabel.setForeground(navy);
        root.add(titleLabel, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridLayout(3, 2, 10, 10));
        form.setBackground(new Color(245, 247, 250));
        form.setBorder(new EmptyBorder(12, 12, 12, 12));

        JTextField webUrlField = new JTextField(currentWebUrl != null ? currentWebUrl : "");
        webUrlField.setToolTipText("VD: https://my-cloud.trycloudflare.com (Để trống nếu dùng mạng LAN/UPnP)");

        JTextField tcpEndpointField = new JTextField(currentTcpEndpoint != null ? currentTcpEndpoint : "");
        tcpEndpointField.setToolTipText("VD: 0.tcp.ap.ngrok.io:14523");

        form.add(new JLabel("Tunnel Web URL (HTTPS):"));
        form.add(webUrlField);
        form.add(new JLabel("Tunnel TCP Endpoint (Host:Port):"));
        form.add(tcpEndpointField);
        form.add(new JLabel("Lưu ý:"));
        form.add(new JLabel("Để trống nếu chỉ chạy nội bộ LAN"));

        root.add(form, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setBackground(Color.WHITE);

        JButton cancelBtn = new JButton("Hủy");
        cancelBtn.addActionListener(e -> dispose());

        JButton saveBtn = new JButton("Lưu cấu hình Tunnel");
        saveBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        saveBtn.setForeground(Color.WHITE);
        saveBtn.setBackground(blue);
        saveBtn.setFocusPainted(false);
        saveBtn.addActionListener(e -> {
            this.tunnelWebUrl = webUrlField.getText().trim();
            this.tunnelTcpEndpoint = tcpEndpointField.getText().trim();
            this.confirmed = true;
            dispose();
        });

        buttons.add(cancelBtn);
        buttons.add(saveBtn);
        root.add(buttons, BorderLayout.SOUTH);

        setContentPane(root);
    }

    public boolean isConfirmed() { return confirmed; }
    public String getTunnelWebUrl() { return tunnelWebUrl; }
    public String getTunnelTcpEndpoint() { return tunnelTcpEndpoint; }
}