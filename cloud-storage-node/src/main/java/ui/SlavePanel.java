package ui;

import config.NodeConfig;
import network.cluster.SlaveSyncClient;
import network.tunnel.EndpointParser;
import protocol.binary.BinaryPacketCodec;
import protocol.binary.PacketSender;
import protocol.binary.PacketType;
import service.NodeEngine;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public class SlavePanel extends JPanel {

    private final Color navy = new Color(25, 45, 75);
    private final Color blue = new Color(45, 115, 220);
    private final Color lightBg = new Color(245, 247, 250);
    private final Color successGreen = new Color(40, 167, 69);
    private final Color dangerRed = new Color(220, 53, 69);

    private final NodeEngine engine;
    private final List<String> sharedLogs;

    private JLabel storageStatLabel;
    private JProgressBar storageBar;
    private JLabel latencyStatLabel;
    private JLabel latencyQualityLabel;
    private JLabel masterInfoLabel;
    private JLabel heartbeatStatusLabel;
    private DefaultListModel<String> logListModel;

    public SlavePanel(NodeEngine engine, List<String> sharedLogs) {
        this.engine = engine;
        this.sharedLogs = sharedLogs;

        setLayout(new BorderLayout(0, 12));
        setBackground(lightBg);
        setBorder(new EmptyBorder(15, 20, 15, 20));

        add(createTopMetricsPanel(), BorderLayout.NORTH);
        add(createCenterContent(), BorderLayout.CENTER);
    }

    private JPanel createTopMetricsPanel() {
        JPanel grid = new JPanel(new GridLayout(1, 3, 14, 0));
        grid.setOpaque(false);

        // Card 1: Dung lượng thực tế trên Slave
        JPanel storageCard = new JPanel(new BorderLayout(0, 8));
        storageCard.setBackground(Color.WHITE);
        storageCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, blue),
                new EmptyBorder(12, 14, 12, 14)
        ));
        JLabel sTitle = new JLabel("Dung lượng lưu trữ Chunk (Slave)");
        sTitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        sTitle.setForeground(Color.GRAY);

        storageStatLabel = new JLabel("0 GB / 0 GB");
        storageStatLabel.setFont(new Font("Segoe UI", Font.BOLD, 16));
        storageStatLabel.setForeground(navy);

        storageBar = new JProgressBar(0, 100);
        storageBar.setStringPainted(true);
        storageBar.setPreferredSize(new Dimension(200, 18));

        storageCard.add(sTitle, BorderLayout.NORTH);
        storageCard.add(storageStatLabel, BorderLayout.CENTER);
        storageCard.add(storageBar, BorderLayout.SOUTH);

        // Card 2: Độ trễ PING/PONG tới Master
        JPanel latencyCard = new JPanel(new BorderLayout(0, 6));
        latencyCard.setBackground(Color.WHITE);
        latencyCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, successGreen),
                new EmptyBorder(12, 14, 12, 14)
        ));
        JLabel lTitle = new JLabel("Độ trễ TCP tới Master Node");
        lTitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        lTitle.setForeground(Color.GRAY);

        latencyStatLabel = new JLabel("-- ms");
        latencyStatLabel.setFont(new Font("Segoe UI", Font.BOLD, 20));
        latencyStatLabel.setForeground(successGreen);

        latencyQualityLabel = new JLabel("Chưa kiểm tra...");
        latencyQualityLabel.setFont(new Font("Segoe UI", Font.ITALIC, 12));

        latencyCard.add(lTitle, BorderLayout.NORTH);
        latencyCard.add(latencyStatLabel, BorderLayout.CENTER);
        latencyCard.add(latencyQualityLabel, BorderLayout.SOUTH);

        // Card 3: Trạng thái Heartbeat
        JPanel masterCard = new JPanel(new BorderLayout(0, 6));
        masterCard.setBackground(Color.WHITE);
        masterCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, navy),
                new EmptyBorder(12, 14, 12, 14)
        ));
        JLabel mTitle = new JLabel("Master liên kết & Nhịp tim (Heartbeat)");
        mTitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        mTitle.setForeground(Color.GRAY);

        masterInfoLabel = new JLabel("Master: --");
        masterInfoLabel.setFont(new Font("Segoe UI", Font.BOLD, 13));
        masterInfoLabel.setForeground(navy);

        heartbeatStatusLabel = new JLabel("Đang chờ đồng bộ...");
        heartbeatStatusLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));

        masterCard.add(mTitle, BorderLayout.NORTH);
        masterCard.add(masterInfoLabel, BorderLayout.CENTER);
        masterCard.add(heartbeatStatusLabel, BorderLayout.SOUTH);

        grid.add(storageCard);
        grid.add(latencyCard);
        grid.add(masterCard);
        return grid;
    }

    private JPanel createCenterContent() {
        JPanel center = new JPanel(new BorderLayout(0, 10));
        center.setOpaque(false);

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        toolbar.setBackground(Color.WHITE);
        toolbar.setBorder(BorderFactory.createLineBorder(new Color(225, 230, 238)));

        JButton refreshBtn = new JButton("🔄 Ping Master & Làm mới thống kê");
        refreshBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        refreshBtn.setForeground(Color.WHITE);
        refreshBtn.setBackground(blue);
        refreshBtn.setFocusPainted(false);
        refreshBtn.addActionListener(e -> refreshStats());

        JButton tunnelBtn = new JButton("🌐 Cấu hình Public TCP Tunnel cho Slave");
        tunnelBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        tunnelBtn.setForeground(Color.WHITE);
        tunnelBtn.setBackground(new Color(111, 66, 193));
        tunnelBtn.setFocusPainted(false);
        tunnelBtn.addActionListener(e -> {
            NodeConfig cfg = engine.getConfig();
            TunnelDialog dialog = new TunnelDialog(null, cfg.getNodeName(), cfg.getTunnelWebUrl(), cfg.getTunnelTcpEndpoint());
            dialog.setVisible(true);
            if (dialog.isConfirmed()) {
                cfg.saveTunnelConfig(dialog.getTunnelWebUrl(), dialog.getTunnelTcpEndpoint());
                JOptionPane.showMessageDialog(this, "Đã cập nhật Tunnel TCP Endpoint cho Slave!");
            }
        });

        toolbar.add(refreshBtn);
        toolbar.add(tunnelBtn);
        center.add(toolbar, BorderLayout.NORTH);

        logListModel = new DefaultListModel<>();
        for (String s : sharedLogs) {
            logListModel.addElement(s);
        }
        JList<String> logList = new JList<>(logListModel);
        logList.setFont(new Font("Consolas", Font.PLAIN, 12));
        JScrollPane logScroll = new JScrollPane(logList);
        logScroll.setBorder(BorderFactory.createTitledBorder("Nhật ký hoạt động & Đồng bộ Chunk trên Slave Node"));

        center.add(logScroll, BorderLayout.CENTER);
        return center;
    }

    public void appendLog(String msg) {
        if (logListModel != null) {
            if (logListModel.size() > 300) {
                logListModel.remove(0);
            }
            logListModel.addElement(msg);
        }
    }

    public void refreshStats() {
        NodeConfig cfg = engine.getConfig();
        long maxCap = cfg.getMaxCapacityBytes();
        long usedByChunks = (engine.getChunkStorageService() != null)
                ? engine.getChunkStorageService().calculateUsedStorageBytes()
                : 0L;
        int percent = (int) Math.min(100, (usedByChunks * 100L) / Math.max(1, maxCap));

        storageStatLabel.setText(MasterPanel.formatBytes(usedByChunks) + " / " + MasterPanel.formatBytes(maxCap));
        storageBar.setValue(percent);
        storageBar.setString("Đã chứa " + percent + "% hạn mức");

        SlaveSyncClient syncClient = (engine.getSlaveCoordinator() != null)
                ? engine.getSlaveCoordinator().getSlaveClient()
                : null;

        String masterEp = (syncClient != null)
                ? syncClient.getTargetMasterEndpoint()
                : cfg.getMasterHost() + ":" + cfg.getMasterTcpPort();
        masterInfoLabel.setText("Master: " + masterEp);

        if (syncClient != null && syncClient.isConnectedToMaster()) {
            String lastTime = new SimpleDateFormat("HH:mm:ss").format(new Date(syncClient.getLastSuccessfulHeartbeat()));
            heartbeatStatusLabel.setText("● Đã kết nối cụm (Heartbeat lúc " + lastTime + ")");
            heartbeatStatusLabel.setForeground(successGreen);
        } else {
            heartbeatStatusLabel.setText("○ Đang kết nối / Chờ nhịp tim...");
            heartbeatStatusLabel.setForeground(dangerRed);
        }

        // Đo độ trễ thực tế bằng gói PING/PONG nhị phân của common
        CompletableFuture.runAsync(() -> {
            long rtt = measureMasterPing(masterEp);
            SwingUtilities.invokeLater(() -> {
                if (rtt >= 0) {
                    latencyStatLabel.setText(rtt + " ms");
                    latencyStatLabel.setForeground(rtt < 50 ? successGreen : new Color(255, 153, 0));
                    latencyQualityLabel.setText(rtt < 30 ? "● Kết nối LAN siêu tốc" : "● Kết nối ổn định");
                } else {
                    latencyStatLabel.setText("Timeout");
                    latencyStatLabel.setForeground(dangerRed);
                    latencyQualityLabel.setText("○ Không phản hồi PING");
                }
            });
        });
    }

    private long measureMasterPing(String endpoint) {
        EndpointParser.HostPort hp = EndpointParser.parse(endpoint, 9000);
        if (hp == null) {
            return -1;
        }
        long start = System.nanoTime();
        try (Socket socket = engine.getConfig().createTcpClientSocket(hp.host(), hp.port()); OutputStream out = socket.getOutputStream(); InputStream in = socket.getInputStream()) {
            socket.setSoTimeout(3000);
            PacketSender.sendPing(out);
            BinaryPacketCodec.BinaryFrame frame = BinaryPacketCodec.readFrame(in);
            if (frame.type() == PacketType.PONG) {
                return (System.nanoTime() - start) / 1_000_000L;
            }
        } catch (Exception ignored) {
        }
        return -1;
    }
}
