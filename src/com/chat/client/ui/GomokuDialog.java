package com.chat.client.ui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

/**
 * 五子棋棋盘：只在服务端确认后落子，避免两端棋盘不一致。
 */
public final class GomokuDialog extends JDialog {

    public interface Actions {
        void move(int x, int y);

        void resign();
    }

    private static final int SIZE = 15;
    private static final int CELL = 32;
    private static final int MARGIN = 24;

    private final long myId;
    private final long blackId;
    private final String opponent;
    private final Actions actions;
    private final int[][] board = new int[SIZE][SIZE];
    private final JLabel statusLabel = new JLabel(" ");
    private final BoardPanel boardPanel = new BoardPanel();

    private long turnUserId;
    private boolean finished;
    private int lastX = -1;
    private int lastY = -1;

    public GomokuDialog(JFrame owner, long myId, long blackId, long nextUserId,
                        String blackName, String whiteName, Actions actions) {
        super(owner, "五子棋", false);
        this.myId = myId;
        this.blackId = blackId;
        this.turnUserId = nextUserId;
        this.actions = actions;
        this.opponent = myId == blackId ? whiteName : blackName;

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setLayout(new BorderLayout(0, 8));
        add(boardPanel, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 14, 12, 14));
        statusLabel.setForeground(new Color(0x5F6368));
        bottom.add(statusLabel, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        JButton resign = new JButton("认输");
        resign.addActionListener(e -> confirmResign());
        JButton close = new JButton("关闭");
        close.addActionListener(e -> {
            if (confirmExit()) {
                dispose();
            }
        });
        buttons.add(resign);
        buttons.add(close);
        bottom.add(buttons, BorderLayout.EAST);
        add(bottom, BorderLayout.SOUTH);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (confirmExit()) {
                    dispose();
                }
            }
        });

        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
        updateStatus();
    }

    /** 服务端确认后的落子广播。 */
    public void applyMove(int x, int y, long userId, long nextUserId) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE) {
            return;
        }
        board[y][x] = userId == blackId ? 1 : 2;
        lastX = x;
        lastY = y;
        turnUserId = nextUserId;
        boardPanel.repaint();
        updateStatus();
    }

    /** 终局：带最后一手坐标时先把制胜子补上。 */
    public void finish(int x, int y, long userId, long winnerId, boolean draw, String reason) {
        if (x >= 0 && y >= 0) {
            applyMove(x, y, userId, turnUserId);
        }
        finished = true;
        String result;
        if (draw || winnerId == 0) {
            result = "本局结束 · 流局";
        } else if (winnerId == myId) {
            result = "你赢了";
        } else {
            result = "你输了";
        }
        if ("resign".equals(reason)) {
            result += winnerId == myId ? " · 对方认输" : " · 你已认输";
        } else if ("timeout".equals(reason)) {
            result = "本局结束 · 超时流局";
        }
        statusLabel.setText(result);
        JOptionPane.showMessageDialog(this, result, "五子棋", JOptionPane.INFORMATION_MESSAGE);
    }

    private void updateStatus() {
        if (finished) {
            return;
        }
        String side = myId == blackId ? "黑" : "白";
        statusLabel.setText(turnUserId == myId
                ? "轮到你落子 · 你执" + side
                : "等待 " + opponent + " 落子 · 你执" + side);
    }

    private void confirmResign() {
        if (finished) {
            return;
        }
        int choice = JOptionPane.showConfirmDialog(this, "确定认输吗？", "五子棋", JOptionPane.YES_NO_OPTION);
        if (choice == JOptionPane.YES_OPTION) {
            finished = true;
            actions.resign();
            statusLabel.setText("你已认输");
        }
    }

    private boolean confirmExit() {
        if (finished) {
            return true;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "对局还没结束，退出视为认输，确定吗？", "五子棋", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return false;
        }
        finished = true;
        actions.resign();
        return true;
    }

    private void handleClick(Point point) {
        if (finished) {
            return;
        }
        int x = Math.round((point.x - MARGIN) / (float) CELL);
        int y = Math.round((point.y - MARGIN) / (float) CELL);
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE) {
            return;
        }
        if (turnUserId != myId) {
            statusLabel.setText("还没轮到你");
            return;
        }
        if (board[y][x] != 0) {
            statusLabel.setText("这里已经有棋子");
            return;
        }
        actions.move(x, y);
    }

    private final class BoardPanel extends JPanel {

        private BoardPanel() {
            int side = MARGIN * 2 + CELL * (SIZE - 1);
            setPreferredSize(new Dimension(side, side));
            setBackground(new Color(0xE7C891));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    handleClick(e.getPoint());
                }
            });
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            g.setColor(new Color(0x6B4F2A));
            g.setStroke(new BasicStroke(1f));
            int end = MARGIN + CELL * (SIZE - 1);
            for (int i = 0; i < SIZE; i++) {
                int offset = MARGIN + i * CELL;
                g.drawLine(MARGIN, offset, end, offset);
                g.drawLine(offset, MARGIN, offset, end);
            }

            g.setColor(new Color(0x6B4F2A));
            for (int[] star : new int[][]{{3, 3}, {3, 11}, {11, 3}, {11, 11}, {7, 7}}) {
                int cx = MARGIN + star[0] * CELL;
                int cy = MARGIN + star[1] * CELL;
                g.fillOval(cx - 3, cy - 3, 6, 6);
            }

            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    if (board[y][x] != 0) {
                        drawStone(g, x, y, board[y][x]);
                    }
                }
            }

            if (lastX >= 0) {
                int cx = MARGIN + lastX * CELL;
                int cy = MARGIN + lastY * CELL;
                g.setColor(new Color(0xE53935));
                g.fillOval(cx - 3, cy - 3, 6, 6);
            }
        }

        private void drawStone(Graphics2D g, int x, int y, int color) {
            int cx = MARGIN + x * CELL;
            int cy = MARGIN + y * CELL;
            int radius = CELL / 2 - 2;
            g.setColor(color == 1 ? new Color(0x1B1D20) : Color.WHITE);
            g.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            g.setColor(color == 1 ? new Color(0x000000) : new Color(0xB0B4BA));
            g.drawOval(cx - radius, cy - radius, radius * 2, radius * 2);
        }
    }
}
